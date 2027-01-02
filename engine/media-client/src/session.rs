// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    ffi::{self, Callbacks, NativeClient, NativeLibrary, NativeSinkFactory, NativeSinkOwner},
    pairing,
    stream_restart::RestartState,
};
use oreach_media_api::*;
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicBool, AtomicU64, Ordering},
};
use tokio::sync::Notify;

struct Cancel {
    flag: AtomicBool,
    external: Arc<dyn Cancellation>,
    wake: Notify,
}
impl Cancel {
    async fn wait(&self) {
        loop {
            let wake = self.wake.notified();
            tokio::pin!(wake);
            wake.as_mut().enable();
            if self.is_cancelled() {
                return;
            }
            wake.await;
        }
    }
}
impl Cancellation for Cancel {
    fn cancel(&self) {
        self.flag.store(true, Ordering::Release);
        self.wake.notify_waiters();
    }
    fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Acquire) || self.external.is_cancelled()
    }
}
struct Session {
    context: MediaContext,
    lease: Arc<SessionLease>,
    route: Arc<RouteLease>,
    cancel: Arc<Cancel>,
    callbacks: Arc<Callbacks>,
    native: Mutex<Option<NativeClient>>,
    sinks: Mutex<Option<Box<dyn NativeSinkOwner>>>,
    finished: AtomicBool,
    finished_wake: Notify,
    closed: AtomicBool,
    stop_gate: tokio::sync::Mutex<()>,
}
impl Session {
    fn validate(&self) -> MediaResult<()> {
        self.context.validate_for(&self.lease)?;
        self.route.validate()?;
        if self.lease.is_cancelled()
            || self.cancel.is_cancelled()
            || self.callbacks.terminal.load(Ordering::Acquire)
        {
            return Err(ffi::failure(
                MediaErrorCode::Cancelled,
                MediaStage::Negotiation,
                "媒体操作已取消",
            ));
        }
        Ok(())
    }
    fn interrupt(&self) {
        self.cancel.cancel();
        let h = self.callbacks.handle.load(Ordering::Acquire);
        if h != 0 {
            unsafe {
                (self.callbacks.library.interrupt)(h, std::ptr::null_mut());
            }
        }
    }
    async fn wait_start(&self) {
        loop {
            let wake = self.finished_wake.notified();
            tokio::pin!(wake);
            wake.as_mut().enable();
            if self.finished.load(Ordering::Acquire) {
                return;
            }
            wake.await;
        }
    }
}
#[derive(Default)]
struct Slot {
    active: Option<Arc<Session>>,
    restart: Option<RestartState>,
}
struct Inner {
    library: Arc<NativeLibrary>,
    control: Arc<dyn PairingControl>,
    store: Arc<dyn PairingSecretStore>,
    factory: Arc<dyn NativeSinkFactory>,
    slot: Mutex<Slot>,
}
#[derive(Clone)]
pub struct MoonlightClient {
    inner: Arc<Inner>,
}
impl MoonlightClient {
    pub fn new(
        library: Arc<NativeLibrary>,
        control: Arc<dyn PairingControl>,
        store: Arc<dyn PairingSecretStore>,
        factory: Arc<dyn NativeSinkFactory>,
    ) -> Self {
        Self {
            inner: Arc::new(Inner {
                library,
                control,
                store,
                factory,
                slot: Mutex::new(Slot::default()),
            }),
        }
    }
}
fn poison() -> MediaError {
    ffi::failure(MediaErrorCode::Internal, MediaStage::Stop, "媒体会话锁失效")
}
async fn blocking<T: Send + 'static>(
    s: Arc<Session>,
    f: impl FnOnce(&NativeClient) -> MediaResult<T> + Send + 'static,
) -> MediaResult<T> {
    tokio::task::spawn_blocking(move || {
        s.validate()?;
        let guard = s.native.lock().map_err(|_| poison())?;
        let native = guard.as_ref().ok_or_else(|| {
            ffi::failure(
                MediaErrorCode::InvalidState,
                MediaStage::Request,
                "原生会话尚未创建",
            )
        })?;
        let value = f(native)?;
        s.validate()?;
        Ok(value)
    })
    .await
    .map_err(|_| poison())?
}
async fn cleanup(inner: Arc<Inner>, s: Arc<Session>) -> MediaResult<()> {
    let _stop = s.stop_gate.lock().await;
    if s.closed.load(Ordering::Acquire) {
        return Ok(());
    }
    s.interrupt();
    let work = s.clone();
    tokio::task::spawn_blocking(move || -> MediaResult<()> {
        let mut native = work.native.lock().map_err(|_| poison())?;
        if let Some(client) = native.as_ref() {
            ffi::checked(|e| unsafe { (client.library.stop)(client.handle, e) })?;
        }
        let mut sinks = work.sinks.lock().map_err(|_| poison())?;
        if let Some(owner) = sinks.as_ref() {
            owner.close()?;
        }
        if let Some(client) = native.as_mut() {
            client.destroy()?;
        }
        sinks.take();
        native.take();
        Ok(())
    })
    .await
    .map_err(|_| poison())??;
    s.closed.store(true, Ordering::Release);
    let mut slot = inner.slot.lock().map_err(|_| poison())?;
    if slot.active.as_ref().is_some_and(|old| Arc::ptr_eq(old, &s)) {
        slot.active.take();
    }
    Ok(())
}
async fn run(
    inner: Arc<Inner>,
    s: Arc<Session>,
    r: ClientStart,
    op: OperationContext,
    restart: Option<RestartState>,
) -> MediaResult<MediaSessionId> {
    s.validate()?;
    let caps = inner
        .factory
        .capabilities_for_size(r.options.width, r.options.height);
    if !caps.available
        || !caps.codecs.iter().any(|c| {
            c.codec == r.options.codec
                && c.bit_depths.contains(&r.options.bit_depth)
                && (!r.options.hdr || c.hdr)
                && r.options.width <= c.max_width
                && r.options.height <= c.max_height
                && r.options.fps <= c.max_fps
        })
    {
        return Err(ffi::failure(
            MediaErrorCode::DecoderUnavailable,
            MediaStage::Decode,
            "平台sink不支持请求的视频格式",
        ));
    }
    if r.options.audio != AudioMode::Muted
        && (!caps.audio.playback || !caps.audio.modes.contains(&r.options.audio))
    {
        return Err(ffi::failure(
            MediaErrorCode::AudioUnavailable,
            MediaStage::Audio,
            "平台sink不支持请求的音频模式",
        ));
    }
    if r.route
        .descriptor()
        .max_datagram_size
        .is_some_and(|n| n < r.options.packet_size + 10)
    {
        return Err(ffi::failure(
            MediaErrorCode::MtuUnsupported,
            MediaStage::Route,
            "route数据报容量不足",
        ));
    }
    let peer = &r.lease.descriptor().peer_device_id;
    if peer.is_empty()
        || peer == "local"
        || peer.contains(['/', '\\'])
        || peer == "."
        || peer == ".."
    {
        return Err(ffi::failure(
            MediaErrorCode::InvalidInput,
            MediaStage::Pairing,
            "peer设备ID不能形成安全存储命名空间",
        ));
    }
    let identity = if let Some(state) = &restart {
        state.identity.clone()
    } else {
        let store = inner.store.clone();
        tokio::task::spawn_blocking(move || pairing::unique_id(store.as_ref()))
            .await
            .map_err(|_| poison())??
    };
    let config = NativeClientConfiguration {
        schema_version: SchemaVersion,
        context: r.context.clone(),
        endpoint: r.route.descriptor().endpoint.clone(),
        offer: r.offer.clone(),
        options: r.options.clone(),
        client_unique_id: identity.clone(),
        secret_namespace: format!("gamestream/v1/{peer}/"),
    };
    let create_session = s.clone();
    let create_inner = inner.clone();
    let surface = r.surface_id;
    let sink_options = r.options.clone();
    tokio::task::spawn_blocking(move || {
        create_session.validate()?;
        let client = create_inner
            .library
            .create(create_session.callbacks.clone())?;
        *create_session.native.lock().map_err(|_| poison())? = Some(client);
        create_session.validate()?;
        let owner = create_inner.factory.create(
            surface,
            &create_session.context,
            &sink_options,
            create_session.callbacks.event_table(),
        )?;
        *create_session.sinks.lock().map_err(|_| poison())? = Some(owner);
        let native = create_session.native.lock().map_err(|_| poison())?;
        let sinks = create_session.sinks.lock().map_err(|_| poison())?;
        create_session.validate()?;
        native
            .as_ref()
            .ok_or_else(poison)?
            .configure(&config, sinks.as_ref().ok_or_else(poison)?.as_ref())
    })
    .await
    .map_err(|_| poison())??;
    s.validate()?;
    if restart.is_some() {
        blocking(s.clone(), |client| client.revalidate_pairing()).await?;
    } else {
        let attempt = pairing::attempt(&s.context)?;
        let client_certificate = blocking(s.clone(), |client| client.certificate()).await?;
        let prepare = PairPrepare {
            client_unique_id: identity.clone(),
            client_name: "Oreach".into(),
            client_certificate,
        };
        let pairing_result: MediaResult<()> = async {
            let server_certificate = tokio::select! {
                result = tokio::time::timeout(std::time::Duration::from_secs(30), pairing::arm(inner.control.as_ref(), s.lease.clone(), &s.context, &attempt, prepare, s.cancel.clone())) => result.map_err(|_| ffi::failure(MediaErrorCode::Timeout, MediaStage::Pairing, "等待主机证书超时"))??,
                _ = s.cancel.wait() => return Err(ffi::failure(MediaErrorCode::Cancelled, MediaStage::Pairing, "连接已取消")),
            };
            let request = NativePairRequest { schema_version: SchemaVersion, attempt: attempt.clone(), client_unique_id: identity.clone(), server_certificate };
            blocking(s.clone(), move |client| client.authenticate(&request)).await
        }.await;
        let payload = if s.cancel.is_cancelled() {
            PairingPayload::Cancel {
                reason: StopReason::Cancelled,
            }
        } else {
            PairingPayload::Completed {
                success: pairing_result.is_ok(),
                error: pairing_result.as_ref().err().cloned(),
            }
        };
        let sent = tokio::time::timeout(
            std::time::Duration::from_secs(5),
            inner.control.send(
                s.lease.clone(),
                pairing::message(&s.context, &attempt, payload),
            ),
        )
        .await
        .map_err(|_| {
            ffi::failure(
                MediaErrorCode::Timeout,
                MediaStage::Pairing,
                "配对结果发送超时",
            )
        })?;
        if pairing_result.is_err() {
            s.interrupt();
        }
        pairing_result?;
        sent?;
    }
    let apps = blocking(s.clone(), |client| client.list()).await?;
    let app = pairing::select(&r.offer.app, apps)?;
    if let Some(state) = &restart {
        state.validate_app(&app)?;
    }
    let selected = app.clone();
    let launch_session = s.clone();
    op.events
        .emit(&s.context, BackendEvent::ApplicationSelected(app.clone()));
    blocking(s.clone(), move |client| {
        let launch = NativeLaunchRequest {
            schema_version: SchemaVersion,
            app,
            resume: false,
        };
        match client.launch(&launch) {
            Err(error) if error.code == MediaErrorCode::Busy => {
                launch_session.validate()?;
                client.launch(&NativeLaunchRequest {
                    resume: true,
                    ..launch
                })
            }
            result => result,
        }
    })
    .await?;
    blocking(s.clone(), |client| {
        ffi::checked(|e| unsafe { (client.library.start)(client.handle, e) })
    })
    .await?;
    // 只有真实 native.start 成功且租约仍有效，才保留下一次重启关联。
    let mut slot = inner.slot.lock().map_err(|_| poison())?;
    s.validate()?;
    let state = restart.unwrap_or_else(|| RestartState::initial(&r, &op, identity, selected));
    slot.restart = Some(state);
    Ok(s.context.media_id)
}
impl MoonlightClient {
    pub(crate) fn restart_supported(&self) -> bool {
        self.inner.library.supports_restart()
    }
    pub(crate) fn start_session(
        &self,
        request: ClientStart,
        operation: OperationContext,
        key: Option<StreamKey>,
    ) -> MediaFuture<'_, MediaSessionId> {
        let inner = self.inner.clone();
        Box::pin(async move {
            request.validate()?;
            tokio::runtime::Handle::try_current().map_err(|_| {
                ffi::failure(
                    MediaErrorCode::InvalidState,
                    MediaStage::Request,
                    "MoonlightClient需要Tokio运行时",
                )
            })?;
            let s = Arc::new(Session {
                context: request.context.clone(),
                lease: request.lease.clone(),
                route: request.route.clone(),
                cancel: Arc::new(Cancel {
                    flag: AtomicBool::new(false),
                    external: operation.cancellation.clone(),
                    wake: Notify::new(),
                }),
                callbacks: Arc::new(Callbacks {
                    context: request.context.clone(),
                    events: operation.events.clone(),
                    store: inner.store.clone(),
                    library: inner.library.clone(),
                    handle: AtomicU64::new(0),
                    terminal: AtomicBool::new(false),
                    presentation_timing: std::sync::Mutex::new(ffi::PresentationWindow::default()),
                }),
                native: Mutex::new(None),
                sinks: Mutex::new(None),
                finished: AtomicBool::new(false),
                finished_wake: Notify::new(),
                closed: AtomicBool::new(false),
                stop_gate: tokio::sync::Mutex::new(()),
            });
            let restart = {
                let mut slot = inner.slot.lock().map_err(|_| poison())?;
                if slot.active.is_some() {
                    return Err(ffi::failure(
                        MediaErrorCode::Busy,
                        MediaStage::Negotiation,
                        "已有Moonlight会话",
                    ));
                }
                s.validate()?;
                let restart = if let Some(key) = key {
                    let state = slot.restart.as_ref().ok_or_else(|| {
                        ffi::failure(
                            MediaErrorCode::InvalidState,
                            MediaStage::Negotiation,
                            "没有可供重启的已成功会话",
                        )
                    })?;
                    state.validate(&request, &key, &operation)?;
                    let mut state = slot.restart.take().ok_or_else(poison)?;
                    state.advance(key, &operation);
                    Some(state)
                } else {
                    slot.restart = None;
                    None
                };
                slot.active = Some(s.clone());
                restart
            };
            request
                .route
                .set_video_bitrate(request.options.bitrate_kbps);
            let monitor = s.clone();
            let monitor_inner = inner.clone();
            tokio::spawn(async move {
                while !monitor.closed.load(Ordering::Acquire) {
                    if monitor.validate().is_err() {
                        monitor.interrupt();
                        monitor.wait_start().await;
                        if let Err(e) = cleanup(monitor_inner, monitor.clone()).await {
                            monitor
                                .callbacks
                                .events
                                .emit(&monitor.context, BackendEvent::Error(e));
                        }
                        return;
                    }
                    tokio::select! {_=tokio::time::sleep(std::time::Duration::from_millis(50))=>{},_=monitor.cancel.wake.notified()=>{}}
                }
            });
            tokio::spawn(async move {
                struct Finish(Arc<Session>);
                impl Drop for Finish {
                    fn drop(&mut self) {
                        self.0.finished.store(true, Ordering::Release);
                        self.0.finished_wake.notify_waiters();
                    }
                }
                let _finish = Finish(s.clone());
                let work_inner = inner.clone();
                let work_session = s.clone();
                let result = tokio::spawn(async move {
                    run(work_inner, work_session, request, operation, restart).await
                })
                .await
                .unwrap_or_else(|_| Err(poison()));
                if let Err(error) = &result {
                    s.callbacks
                        .events
                        .emit(&s.context, BackendEvent::Error(error.clone()));
                    if let Err(cleanup_error) = cleanup(inner, s.clone()).await {
                        s.callbacks
                            .events
                            .emit(&s.context, BackendEvent::Error(cleanup_error));
                    }
                }
                result
            })
            .await
            .map_err(|_| poison())?
        })
    }
}

impl ClientBackend for MoonlightClient {
    fn capabilities(&self) -> RoleCapabilities {
        self.capabilities_for_size(1280, 720)
    }
    fn capabilities_for_size(&self, width: u32, height: u32) -> RoleCapabilities {
        let mut c = self.inner.factory.capabilities_for_size(width, height);
        c.max_sessions = 1;
        c
    }
    fn start(
        &self,
        request: ClientStart,
        operation: OperationContext,
    ) -> MediaFuture<'_, MediaSessionId> {
        self.start_session(request, operation, None)
    }
    fn input(&self, request: &InputBatchRequest) -> MediaResult<InputAccepted> {
        request.validate()?;
        let s = self
            .inner
            .slot
            .lock()
            .map_err(|_| poison())?
            .active
            .clone()
            .ok_or_else(|| {
                ffi::failure(
                    MediaErrorCode::InvalidState,
                    MediaStage::Input,
                    "没有活动媒体会话",
                )
            })?;
        s.validate()?;
        if request.media_id != s.context.media_id || request.generation != s.context.generation {
            return Err(ffi::failure(
                MediaErrorCode::StaleGeneration,
                MediaStage::Input,
                "输入属于旧会话",
            ));
        }
        let guard = s.native.try_lock().map_err(|_| {
            ffi::failure(
                MediaErrorCode::Busy,
                MediaStage::Input,
                "媒体会话正在启动或回收",
            )
        })?;
        guard.as_ref().ok_or_else(poison)?.input(request)
    }
    fn interrupt(&self, context: &MediaContext) {
        if let Ok(slot) = self.inner.slot.lock() {
            if let Some(s) = slot.active.as_ref().filter(|s| s.context == *context) {
                s.interrupt();
            }
        }
    }
    fn stop(&self, context: MediaContext, _reason: StopReason) -> MediaFuture<'_, ()> {
        let inner = self.inner.clone();
        Box::pin(async move {
            let s = inner.slot.lock().map_err(|_| poison())?.active.clone();
            let Some(s) = s else { return Ok(()) };
            if s.context != context {
                return Err(ffi::failure(
                    MediaErrorCode::StaleGeneration,
                    MediaStage::Stop,
                    "停止请求属于旧会话",
                ));
            }
            s.interrupt();
            s.wait_start().await;
            cleanup(inner, s).await
        })
    }
}
