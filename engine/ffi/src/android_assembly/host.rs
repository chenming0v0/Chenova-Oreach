// SPDX-License-Identifier: AGPL-3.0-only
use super::{failure, job::Job};
use oreach_host_android::AndroidHostBackend;
use oreach_media_api::*;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Default)]
struct State {
    prepared: Option<HostPrepared>,
    route: Option<Arc<RouteLease>>,
    attempt: Option<String>,
    verified: Option<MediaResult<()>>,
    completed: bool,
}
pub(super) struct Host {
    native: AndroidHostBackend,
    jobs: Arc<Mutex<Option<Arc<Job>>>>,
    probed: Mutex<Option<RoleCapabilities>>,
    state: Arc<Mutex<State>>,
}
impl Host {
    pub fn new(native: AndroidHostBackend, jobs: Arc<Mutex<Option<Arc<Job>>>>) -> Self {
        Self {
            native,
            jobs,
            probed: Mutex::new(None),
            state: Arc::new(Mutex::new(State::default())),
        }
    }
    fn job(&self) -> MediaResult<Arc<Job>> {
        let job = self
            .jobs
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| failure(MediaErrorCode::Unauthorized, "缺少可信Android会话"))?;
        job.check_media()?;
        Ok(job)
    }
    pub fn probe(&self, caps: RoleCapabilities) {
        *self.probed.lock().unwrap() = Some(caps);
    }
    pub fn bind_route(&self, context: &MediaContext, route: Arc<RouteLease>) -> MediaResult<()> {
        self.job()?.check_media()?;
        route.validate()?;
        let mut state = self.state.lock().unwrap();
        let prepared = state
            .prepared
            .as_ref()
            .ok_or_else(|| failure(MediaErrorCode::InvalidState, "Android host尚未准备"))?;
        if &prepared.context != context
            || &route.descriptor().context != context
            || route.descriptor().endpoint != prepared.endpoint
        {
            return Err(failure(
                MediaErrorCode::StaleGeneration,
                "Android host路由上下文不匹配",
            ));
        }
        if state.route.is_some() {
            return Err(failure(MediaErrorCode::Busy, "Android host路由已绑定"));
        }
        state.route = Some(route);
        Ok(())
    }
    pub async fn completed(
        &self,
        lease: Arc<SessionLease>,
        message: PairingMessage,
    ) -> MediaResult<()> {
        let job = self.job()?;
        let context = job
            .context
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| failure(MediaErrorCode::InvalidState, "没有当前host上下文"))?;
        job.bind_context(&context, &lease)?;
        let success = match message.payload {
            PairingPayload::Completed { success, .. } => success,
            _ => return Err(failure(MediaErrorCode::InvalidInput, "需要配对完成消息")),
        };
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            job.check_media()?;
            {
                let mut state = self.state.lock().unwrap();
                if message.session_id != context.session_id
                    || message.media_id != context.wire_media_id
                    || message.generation != context.generation
                    || state.attempt.as_ref() != Some(&message.attempt_id)
                    || state.completed
                {
                    return Err(failure(
                        MediaErrorCode::StaleGeneration,
                        "配对完成消息属于旧会话或attempt",
                    ));
                }
                state
                    .route
                    .as_ref()
                    .ok_or_else(|| failure(MediaErrorCode::InvalidState, "host路由未绑定"))?
                    .validate()?;
                if !success {
                    state.completed = true;
                    drop(state);
                    self.native.cancel_pairing(&AttemptKey {
                        media_id: context.media_id,
                        generation: context.generation,
                        attempt_id: message.attempt_id,
                    })?;
                    return Ok(());
                }
                if let Some(result) = state.verified.clone() {
                    result?;
                    state.completed = true;
                    return Ok(());
                }
            }
            if Instant::now() >= deadline {
                return Err(failure(
                    MediaErrorCode::PairingFailed,
                    "尚未收到Sunshine真实配对验证",
                ));
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    }
}
struct Events {
    state: Arc<Mutex<State>>,
    downstream: Arc<dyn BackendEvents>,
}
impl BackendEvents for Events {
    fn emit(&self, context: &MediaContext, event: BackendEvent) {
        if let BackendEvent::PairingVerified { attempt_id, result } = &event {
            let mut state = self.state.lock().unwrap();
            if state
                .prepared
                .as_ref()
                .is_some_and(|p| &p.context == context)
                && state.attempt.as_ref() == Some(attempt_id)
            {
                state.verified = Some(result.clone());
            }
        }
        self.downstream.emit(context, event);
    }
}
impl HostBackend for Host {
    fn capabilities(&self) -> RoleCapabilities {
        let actual = self.native.capabilities();
        if actual.available {
            return actual;
        }
        if self.job().is_ok() {
            self.probed.lock().unwrap().clone().unwrap_or(actual)
        } else {
            actual
        }
    }
    fn prepare(
        &self,
        request: HostPrepare,
        mut operation: OperationContext,
    ) -> MediaFuture<'_, HostPrepared> {
        Box::pin(async move {
            self.job()?.bind_context(&request.context, &request.lease)?;
            operation.events = Arc::new(Events {
                state: self.state.clone(),
                downstream: operation.events,
            });
            let ready = HostBackend::prepare(&self.native, request, operation).await?;
            self.state.lock().unwrap().prepared = Some(ready.clone());
            Ok(ready)
        })
    }
    fn arm_pairing(
        &self,
        lease: Arc<SessionLease>,
        attempt: AttemptKey,
        request: PairPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, String> {
        Box::pin(async move {
            self.job()?.check_media()?;
            {
                let mut s = self.state.lock().unwrap();
                s.attempt = Some(attempt.attempt_id.clone());
                s.verified = None;
                s.completed = false;
            }
            self.native
                .arm_pairing(lease, attempt, request, operation)
                .await
        })
    }
    fn cancel_pairing(&self, attempt: &AttemptKey) -> MediaResult<()> {
        self.native.cancel_pairing(attempt)
    }
    fn interrupt(&self, context: &MediaContext) {
        self.native.interrupt(context);
    }
    fn stop(&self, context: MediaContext, reason: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            self.native.stop(context, reason).await?;
            *self.state.lock().unwrap() = State::default();
            self.probed.lock().unwrap().take();
            Ok(())
        })
    }
}

impl Host {
    fn stream_job(&self, key: &StreamKey) -> MediaResult<Arc<Job>> {
        let job = self.job()?;
        key.context.validate_for(&job.lease)?;
        if job.context.lock().unwrap().as_ref() != Some(&key.context) {
            return Err(failure(
                MediaErrorCode::StaleGeneration,
                "流切换不属于当前Android host",
            ));
        }
        Ok(job)
    }
}
impl HostStreamControl for Host {
    fn supports_live_bitrate(&self) -> bool {
        self.native.supports_live_bitrate()
    }
    fn set_live_bitrate(
        &self,
        lease: Arc<SessionLease>,
        key: StreamKey,
        budget: u32,
    ) -> MediaFuture<'_, Option<u32>> {
        Box::pin(async move {
            let job = self.stream_job(&key)?;
            if !Arc::ptr_eq(&job.lease, &lease) {
                return Err(failure(
                    MediaErrorCode::Unauthorized,
                    "码率请求不属于当前媒体授权",
                ));
            }
            let result = self.native.set_live_bitrate(lease, key, budget).await?;
            job.check_media()?;
            Ok(result)
        })
    }
    fn supported(&self) -> bool {
        HostStreamControl::supported(&self.native)
    }
    fn prepare(
        &self,
        lease: Arc<SessionLease>,
        request: StreamPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, StreamPermit> {
        Box::pin(async move {
            let job = self.stream_job(&request.key)?;
            if !Arc::ptr_eq(&job.lease, &lease) {
                return Err(failure(
                    MediaErrorCode::Unauthorized,
                    "流切换不属于同一lease",
                ));
            }
            let result =
                HostStreamControl::prepare(&self.native, lease, request, operation).await?;
            job.check_media()?;
            Ok(result)
        })
    }
    fn drain_and_arm(
        &self,
        permit: StreamPermit,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostQuiescent> {
        Box::pin(async move {
            let job = self.stream_job(&permit.key)?;
            let result = HostStreamControl::drain_and_arm(&self.native, permit, operation).await?;
            job.check_media()?;
            Ok(result)
        })
    }
    fn observe(&self, permit: &StreamPermit) -> MediaResult<Option<HostStreamObservation>> {
        let job = self.stream_job(&permit.key)?;
        let result = HostStreamControl::observe(&self.native, permit)?;
        job.check_media()?;
        Ok(result)
    }
    fn abort_prepare(&self, permit: StreamPermit) -> MediaFuture<'_, bool> {
        Box::pin(async move {
            let job = self.stream_job(&permit.key)?;
            let result = HostStreamControl::abort_prepare(&self.native, permit).await?;
            job.check_media()?;
            Ok(result)
        })
    }
    fn finish(&self, permit: StreamPermit) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            let job = self.stream_job(&permit.key)?;
            HostStreamControl::finish(&self.native, permit).await?;
            job.check_media()
        })
    }
}
