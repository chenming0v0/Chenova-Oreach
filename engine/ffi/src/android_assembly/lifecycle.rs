// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, runtime::AndroidAssembly};
use crate::{
    assembly::{MediaAuthorizationPhase as Phase, PlatformMediaRole as Role},
    Engine, EngineError,
};
use oreach_media_api::*;
use std::{
    num::NonZeroU64,
    sync::atomic::Ordering,
    time::{Duration, Instant},
};

impl AndroidAssembly {
    pub(super) fn start(
        &self,
        engine: &Engine,
        id: u64,
        options: String,
        surface: Option<u64>,
    ) -> Result<String, EngineError> {
        let job = self.current(id)?;
        let mut started = job
            .start
            .try_lock()
            .map_err(|_| error(MediaErrorCode::Busy, "Android媒体启动正在交接"))?;
        job.check()?;
        job.binding.validate(engine)?;
        if started.is_some() {
            return Err(error(MediaErrorCode::Busy, "本次授权已消费"));
        }
        let view = job.view.lock().unwrap().clone();
        if view.phase != Phase::Ready {
            return Err(error(MediaErrorCode::InvalidState, "唯一媒体路由尚未就绪"));
        }
        if options.len() > 65536 {
            return Err(error(MediaErrorCode::InvalidInput, "媒体选项过长"));
        }
        let generation = job.lease.descriptor().generation;
        let session_id = job.lease.descriptor().id.clone();
        let (op, payload) = match view.role {
            Role::Host => {
                if surface.is_some() {
                    return Err(error(MediaErrorCode::InvalidInput, "被控端不接受Surface"));
                }
                let options: HostOptions = serde_json::from_str(&options)
                    .map_err(|_| error(MediaErrorCode::InvalidInput, "被控选项格式错误"))?;
                options.validate()?;
                let capture = options.capture_id.ok_or_else(|| {
                    error(MediaErrorCode::PermissionRequired, "需要本次真实录屏授权")
                })?;
                let host = self
                    .tailnet_host
                    .lock()
                    .unwrap()
                    .clone()
                    .unwrap_or_else(|| self.host.clone());
                host.probe(self.platform.capture_capabilities(capture)?);
                (
                    "media.host.prepare",
                    serde_json::to_string(&HostPrepareRequest {
                        schema_version: SchemaVersion,
                        session_id,
                        generation,
                        options,
                    }),
                )
            }
            Role::Client => {
                let mut options: StreamOptions = serde_json::from_str(&options)
                    .map_err(|_| error(MediaErrorCode::InvalidInput, "客户端选项格式错误"))?;
                options.packet_size = view.packet_size;
                let surface_id = SurfaceId(
                    surface
                        .and_then(NonZeroU64::new)
                        .ok_or_else(|| error(MediaErrorCode::InvalidInput, "需要当前Surface"))?,
                );
                let offer = self.manager.received_offer()?;
                offer.validate_for(job.lease.descriptor())?;
                (
                    "media.client.start",
                    serde_json::to_string(&ClientStartRequest {
                        schema_version: SchemaVersion,
                        session_id,
                        generation,
                        offer,
                        surface_id,
                        options,
                    }),
                )
            }
        };
        job.check()?;
        let accepted = self.manager.request(
            op,
            &payload.map_err(|_| error(MediaErrorCode::Internal, "媒体请求编码失败"))?,
        )?;
        *started = Some(
            serde_json::from_str(&accepted)
                .map_err(|_| error(MediaErrorCode::Internal, "媒体操作响应无效"))?,
        );
        // 即使取消与返回交错也保留真实编号，由release补做stop/Closed。
        if job.check().is_err() {
            self.manager
                .revoke_session(&job.binding.expected.session_id);
        }
        Ok(accepted)
    }
    pub(super) fn authorized(
        &self,
        engine: &Engine,
        id: u64,
        media: u64,
        generation: u64,
        token: u64,
    ) -> Result<(), EngineError> {
        self.platform.validate_token(token)?;
        let job = self.current(id)?;
        job.check()?;
        job.binding.current(engine)?;
        if job.binding.expected.role != Role::Host {
            return Err(error(MediaErrorCode::Unauthorized, "本次批准不是录屏角色"));
        }
        let context = job.context.lock().unwrap();
        match context.as_ref() {
            None if media == 0 && generation == 0 => Ok(()),
            Some(c)
                if c.media_id.0.get() == media
                    && c.generation.0.get() == generation
                    && c.session_id == job.lease.descriptor().id =>
            {
                Ok(())
            }
            _ => Err(error(
                MediaErrorCode::StaleGeneration,
                "录屏回调不属于当前媒体上下文",
            )),
        }
    }
    pub(super) fn interrupt(&self, id: u64) -> Result<(), EngineError> {
        let job = self.current(id)?;
        job.cancel();
        self.manager
            .revoke_session(&job.binding.expected.session_id);
        job.view.lock().unwrap().phase = Phase::Stopping;
        Ok(())
    }
    pub(super) fn release(&self, id: u64) -> Result<(), EngineError> {
        self.interrupt(id)?;
        let _cleanup = self
            .cleanup
            .try_lock()
            .map_err(|_| error(MediaErrorCode::Busy, "另一回收操作尚未结束"))?;
        let job = self.current(id)?;
        if job.released.load(Ordering::Acquire) {
            return Ok(());
        }
        let started = job
            .start
            .try_lock()
            .map_err(|_| error(MediaErrorCode::Busy, "启动仍在交接，保留所有者重试"))?;
        let deadline = Instant::now() + Duration::from_secs(5);
        if let Some(accepted) = started.as_ref() {
            let target = serde_json::to_string(&MediaTarget {
                schema_version: SchemaVersion,
                media_id: accepted.media_id,
                generation: accepted.generation,
            })
            .map_err(|_| error(MediaErrorCode::Internal, "停止请求编码失败"))?;
            self.manager.request("media.stop", &target)?;
            loop {
                let snapshot: MediaSnapshot =
                    serde_json::from_str(&self.manager.request("media.snapshot", &target)?)
                        .map_err(|_| error(MediaErrorCode::Internal, "媒体快照无效"))?;
                if snapshot.phase == MediaPhase::Closed {
                    break;
                }
                if Instant::now() >= deadline {
                    return Err(error(MediaErrorCode::Busy, "媒体尚未Closed，保留资源重试"));
                }
                std::thread::sleep(Duration::from_millis(20));
            }
        }
        while job
            .worker
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|j| !j.is_finished())
        {
            if Instant::now() >= deadline {
                return Err(error(MediaErrorCode::Busy, "路由线程仍在退出"));
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        if let Some(worker) = job.worker.lock().unwrap().take() {
            worker
                .join()
                .map_err(|_| error(MediaErrorCode::Internal, "路由线程异常"))?;
        }
        self.manager
            .revoke_session(&job.binding.expected.session_id);
        loop {
            match self.manager.configure(self.base.clone()) {
                Ok(()) => break,
                Err(e) if e.code == MediaErrorCode::Busy && Instant::now() < deadline => {
                    std::thread::sleep(Duration::from_millis(20))
                }
                Err(e) => return Err(e.into()),
            }
        }
        self.manager.configure_stream_v2(self.streams.clone())?;
        let proxy = self.proxy.lock().unwrap().clone();
        if let Some(proxy) = proxy {
            let runtime = tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
                .map_err(|_| error(MediaErrorCode::Io, "回收运行期不可用"))?;
            runtime.block_on(proxy.shutdown())?;
            self.proxy.lock().unwrap().take();
        }
        self.tailnet_host.lock().unwrap().take();
        job.context.lock().unwrap().take();
        self.secrets.bind(None);
        job.released.store(true, Ordering::Release);
        job.view.lock().unwrap().phase = Phase::Cancelled;
        Ok(())
    }
    pub(crate) fn close(&self) -> Result<(), EngineError> {
        self.closing.store(true, Ordering::Release);
        let id = self
            .jobs
            .lock()
            .unwrap()
            .as_ref()
            .map(|j| j.view.lock().unwrap().authorization_id);
        if let Some(id) = id {
            self.release(id)?;
        }
        Ok(())
    }
}
