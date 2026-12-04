// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    error, MediaAuthorizationPhase as Phase, MediaAuthorizationView as View,
    PlatformMediaRole as Role, WindowsAssembly,
};
use crate::{Engine, EngineError};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_core::media::{ApprovedMedia, MediaConnectCancel, RouteTransport};
use oreach_media_api::{Cancellation, MediaErrorCode as Code};
use std::{
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex,
    },
    thread::JoinHandle,
    time::{Duration, Instant},
};

pub(super) struct Job {
    pub view: Mutex<View>,
    cancelled: AtomicBool,
    handles: Mutex<Vec<MediaConnectCancel>>,
    worker: Mutex<Option<JoinHandle<()>>>,
    released: AtomicBool,
    pub control: Option<super::control_plane::windows::ControlBinding>,
    // 只串行分配操作与release；cancel绝不取得此锁。
    pub start: Mutex<Option<oreach_media_api::OperationAccepted>>,
}
impl Cancellation for Job {
    fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
        if let Some(control) = &self.control {
            control.cancel();
        }
        for handle in self.handles.lock().unwrap().iter() {
            handle.cancel();
        }
    }
    fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }
}
impl Job {
    pub fn check(&self) -> Result<(), EngineError> {
        if self.is_cancelled() {
            Err(error(Code::Cancelled, "媒体连接已取消"))
        } else {
            if let Some(control) = &self.control {
                control.check()?;
            }
            Ok(())
        }
    }
    pub(super) fn add_cancel(&self, handle: MediaConnectCancel) {
        let mut handles = self.handles.lock().unwrap();
        if self.is_cancelled() {
            handle.cancel();
        }
        handles.push(handle);
    }
    pub fn bind_transport(&self, transport: &RouteTransport) {
        self.add_cancel(transport.session.cancel_handle());
        self.bind_lease(&transport.lease);
    }
    pub fn bind_lease(&self, lease: &oreach_media_api::SessionLease) {
        let mut view = self.view.lock().unwrap();
        view.session_id = Some(lease.descriptor().id.clone());
        view.peer_device_id = Some(lease.descriptor().peer_device_id.clone());
        view.generation = lease.descriptor().generation.0.get();
        view.phase = Phase::Preparing;
    }
}
impl WindowsAssembly {
    pub(super) fn current(&self, id: u64) -> Result<Arc<Job>, EngineError> {
        self.job
            .lock()
            .unwrap()
            .as_ref()
            .filter(|j| j.view.lock().unwrap().authorization_id == id)
            .cloned()
            .ok_or_else(|| error(Code::StaleHandle, "媒体授权编号已失效"))
    }
    pub(super) fn begin(
        self: &Arc<Self>,
        role: Role,
        work: impl FnOnce(&Arc<Job>) -> Result<ApprovedMedia, EngineError> + Send + 'static,
    ) -> Result<u64, EngineError> {
        let manager = self.manager.clone();
        self.begin_transport(role, move |job| Ok(manager.authorize(work(job)?)?))
    }
    pub(super) fn begin_transport(
        self: &Arc<Self>,
        role: Role,
        work: impl FnOnce(&Arc<Job>) -> Result<RouteTransport, EngineError> + Send + 'static,
    ) -> Result<u64, EngineError> {
        self.begin_bound_transport(role, None, move |job| work(job).map(Some))
    }
    pub(super) fn begin_bound_transport(
        self: &Arc<Self>,
        role: Role,
        control: Option<super::control_plane::windows::ControlBinding>,
        work: impl FnOnce(&Arc<Job>) -> Result<Option<RouteTransport>, EngineError> + Send + 'static,
    ) -> Result<u64, EngineError> {
        let _cleanup = self.cleanup.lock().unwrap();
        if self.closing.load(Ordering::Acquire) {
            return Err(error(Code::InvalidState, "媒体入口正在关闭"));
        }
        let mut slot = self.job.lock().unwrap();
        if slot
            .as_ref()
            .is_some_and(|j| !j.released.load(Ordering::Acquire))
        {
            return Err(error(Code::Busy, "请先停止并回收上一次连接"));
        }
        self.manager.configure(self.base.clone())?;
        self.manager.configure_stream_v2(self.streams.clone())?;
        if let Some(tailnet) = control.as_ref().and_then(|c| c.tailnet.as_ref()) {
            self.secrets.bind_tailnet(tailnet.namespace());
        } else {
            self.secrets
                .bind(control.as_ref().map(|c| c.expected.profile_id.as_str()));
        }
        static NEXT: AtomicU64 = AtomicU64::new(1);
        let id = NEXT
            .try_update(Ordering::Relaxed, Ordering::Relaxed, |v| v.checked_add(1))
            .map_err(|_| error(Code::Busy, "授权编号耗尽"))?;
        let job = Arc::new(Job {
            view: Mutex::new(View {
                authorization_id: id,
                role,
                phase: Phase::Connecting,
                invitation: None,
                session_id: control.as_ref().map(|c| c.expected.session_id.clone()),
                peer_device_id: control.as_ref().map(|c| c.expected.peer_device_id.clone()),
                generation: control.as_ref().map_or(0, |c| c.expected.generation),
                packet_size: 0,
                failure: None,
            }),
            cancelled: AtomicBool::new(false),
            handles: Mutex::new(Vec::new()),
            worker: Mutex::new(None),
            released: AtomicBool::new(false),
            control,
            start: Mutex::new(None),
        });
        *slot = Some(job.clone());
        let assembly = self.clone();
        let running = job.clone();
        let join = std::thread::Builder::new()
            .name("oreach-media-authorize".into())
            .spawn(move || {
                let result = (|| {
                    // 即使取消刚好到达，也先记录已登记会话以便统一撤销和join。
                    let transport = work(&running)?;
                    let lease = if let Some(transport) = &transport {
                        running.bind_transport(transport);
                        transport.lease.clone()
                    } else {
                        running
                            .control
                            .as_ref()
                            .and_then(|c| c.tailnet.as_ref())
                            .ok_or_else(|| error(Code::Unauthorized, "缺少Tailnet owner"))?
                            .owner()?
                            .lease()
                    };
                    // client先由同manager接收真实offer，再交接唯一acceptor。
                    if matches!(role, Role::Client) {
                        let deadline = Instant::now() + Duration::from_secs(60);
                        loop {
                            running.check()?;
                            match assembly.manager.received_offer() {
                                Ok(offer) => {
                                    offer.validate_for(lease.descriptor())?;
                                    break;
                                }
                                Err(e)
                                    if e.code == Code::InvalidState
                                        && Instant::now() < deadline =>
                                {
                                    std::thread::sleep(Duration::from_millis(20));
                                }
                                Err(e) => return Err(e.into()),
                            }
                        }
                    }
                    match transport {
                        Some(transport) => assembly.install(transport, &running),
                        None => assembly.install_tailnet(&running),
                    }
                })();
                let failed = result.is_err() || running.is_cancelled();
                let mut view = running.view.lock().unwrap();
                match result {
                    Ok(packet) if !running.is_cancelled() => {
                        view.packet_size = packet;
                        view.phase = Phase::Ready;
                    }
                    Ok(_) => {
                        view.phase = Phase::Cancelled;
                    }
                    Err(e) => {
                        view.phase = if running.is_cancelled() {
                            Phase::Cancelled
                        } else {
                            Phase::Failed
                        };
                        let EngineError::Failure { detail, .. } = e;
                        view.failure = Some(
                            serde_json::from_str::<oreach_media_api::RequestFailure>(&detail)
                                .map(|failure| {
                                    if failure.error.code == Code::MtuUnsupported {
                                        "当前线路可用的数据包大小不足，暂时无法建立远程画面连接。"
                                            .into()
                                    } else {
                                        failure.error.detail
                                    }
                                })
                                .unwrap_or(detail),
                        );
                    }
                }
                let session = view.session_id.clone();
                drop(view);
                if failed {
                    running.cancel();
                    if let Some(session) = session {
                        assembly.manager.revoke_session(&session);
                    }
                }
            });
        match join {
            Ok(join) => *job.worker.lock().unwrap() = Some(join),
            Err(_) => {
                job.cancel();
                let mut view = job.view.lock().unwrap();
                view.phase = Phase::Failed;
                view.failure = Some("无法启动媒体连接线程".into());
                if let Some(session) = &view.session_id {
                    self.manager.revoke_session(session);
                }
            }
        }
        Ok(id)
    }
    pub(super) fn cancel(&self, id: u64) -> Result<(), EngineError> {
        let job = self.current(id)?;
        if job.released.load(Ordering::Acquire) {
            return Ok(());
        }
        job.cancel();
        let session = {
            let mut view = job.view.lock().unwrap();
            if job.released.load(Ordering::Acquire) {
                return Ok(());
            }
            view.phase = Phase::Stopping;
            view.session_id.clone()
        };
        if let Some(session) = session {
            self.manager.revoke_session(&session);
        }
        self.interrupt_virtual_display(id);
        Ok(())
    }
    pub(super) fn release(&self, id: u64) -> Result<(), EngineError> {
        let _cleanup = self.cleanup.lock().unwrap();
        let job = self.current(id)?;
        if job.released.load(Ordering::Acquire) {
            return Ok(());
        }
        job.cancel();
        self.interrupt_virtual_display(id);
        let started = job
            .start
            .try_lock()
            .map_err(|_| error(Code::Busy, "媒体开始请求仍在交接，请重试停止"))?;
        let deadline = Instant::now() + Duration::from_secs(5);
        if let Some(accepted) = started.as_ref() {
            let target = serde_json::to_string(&oreach_media_api::MediaTarget {
                schema_version: oreach_media_api::SchemaVersion,
                media_id: accepted.media_id,
                generation: accepted.generation,
            })
            .map_err(|_| error(Code::Internal, "停止请求编码失败"))?;
            self.manager.request("media.stop", &target)?;
            loop {
                let raw = self.manager.request("media.snapshot", &target)?;
                let snapshot: oreach_media_api::MediaSnapshot = serde_json::from_str(&raw)
                    .map_err(|_| error(Code::Internal, "媒体快照无效"))?;
                if snapshot.phase == oreach_media_api::MediaPhase::Closed {
                    break;
                }
                if Instant::now() >= deadline {
                    return Err(error(Code::Busy, "媒体尚未Closed，请重试停止"));
                }
                std::thread::sleep(Duration::from_millis(20));
            }
        }
        loop {
            if job
                .worker
                .lock()
                .unwrap()
                .as_ref()
                .is_none_or(|j| j.is_finished())
            {
                break;
            }
            if Instant::now() >= deadline {
                return Err(error(Code::Busy, "连接线程仍在回收，请重试停止"));
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        if let Some(join) = job.worker.lock().unwrap().take() {
            join.join()
                .map_err(|_| error(Code::Internal, "连接线程异常退出"))?;
        }
        if let Some(session) = job.view.lock().unwrap().session_id.clone() {
            self.manager.revoke_session(&session);
        }
        loop {
            match self.manager.configure(self.base.clone()) {
                Ok(()) => break,
                Err(e) if e.code == Code::Busy && Instant::now() < deadline => {
                    std::thread::sleep(Duration::from_millis(10))
                }
                Err(e) => return Err(e.into()),
            }
        }
        self.manager.configure_stream_v2(self.streams.clone())?;
        // configure失败前创建的代理也保留在slot中，完整join后才释放。
        let proxy = self.routes.0.lock().unwrap().clone();
        if let Some(proxy) = proxy {
            let runtime = tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
                .map_err(|_| error(Code::Io, "媒体回收运行期不可用"))?;
            runtime.block_on(proxy.shutdown())?;
            self.routes.0.lock().unwrap().take();
        }
        self.stop_virtual_display(id)?;
        let mut view = job.view.lock().unwrap();
        view.phase = Phase::Cancelled;
        view.invitation = None;
        self.secrets.bind(None);
        job.released.store(true, Ordering::Release);
        Ok(())
    }
    pub(crate) fn close(&self) -> Result<(), EngineError> {
        self.closing.store(true, Ordering::Release);
        let id = self
            .job
            .lock()
            .unwrap()
            .as_ref()
            .map(|j| j.view.lock().unwrap().authorization_id);
        if let Some(id) = id {
            self.cancel(id)?;
            self.release(id)?;
        }
        Ok(())
    }
}
pub(super) fn peer(key: &str, confirmed: bool) -> Result<[u8; 32], EngineError> {
    if !confirmed {
        return Err(error(
            Code::PermissionRequired,
            "请先核对设备身份并明确批准本次连接",
        ));
    }
    URL_SAFE_NO_PAD
        .decode(key)
        .ok()
        .and_then(|b| b.try_into().ok())
        .ok_or_else(|| error(Code::InvalidInput, "请输入对方完整的设备身份公钥"))
}
impl Engine {
    /// 65已在同一manager授权时接收它交出的唯一读者，不重复authorize。
    pub fn install_media_transport(
        self: &Arc<Self>,
        transport: RouteTransport,
        role: Role,
    ) -> Result<u64, EngineError> {
        self.windows_assembly()?
            .begin_transport(role, move |_| Ok(transport))
    }
    /// 65完成业务批准后可直接交付真实ApprovedMedia；不经过JSON和诊断会话。
    pub fn install_approved_media(
        self: &Arc<Self>,
        approved: ApprovedMedia,
        role: Role,
    ) -> Result<u64, EngineError> {
        self.windows_assembly()?.begin(role, move |_| Ok(approved))
    }
}
