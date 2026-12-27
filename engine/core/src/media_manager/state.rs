// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    authorization::Authorization, cancellation::Signal, control::ControlWire, events::Journal, *,
};
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc, Arc, Mutex, Weak,
    },
    thread::JoinHandle,
};

pub(super) static CLIENT_BUSY: AtomicBool = AtomicBool::new(false);
#[derive(Clone)]
pub struct MediaManager {
    pub(crate) inner: Arc<Inner>,
}
pub(crate) struct Inner {
    pub adapters: Mutex<MediaAdapters>,
    pub platform: Arc<dyn PlatformAccess>,
    pub stream_adapters: Mutex<StreamAdaptersV2>,
    pub stream_route_validation: Mutex<Option<Arc<StreamRouteValidation>>>,
    pub auth: Mutex<Option<Arc<Auth>>>,
    pub sessions: Mutex<HashMap<MediaSessionId, Arc<Running>>>,
    pub active: Mutex<Option<MediaSessionId>>,
    pub events: Mutex<Journal>,
    pub closed: AtomicBool,
    pub retiring: Mutex<Option<JoinHandle<MediaResult<()>>>>,
}
pub(crate) struct Auth {
    pub retired: AtomicBool,
    pub role: MediaRole,
    pub features: Mutex<super::stream_features::FeatureState>,
    pub stream_incoming: Mutex<mpsc::Receiver<super::stream_wire::Envelope>>,
    pub kind: RouteKind,
    pub remote_offer: Mutex<Option<MediaOffer>>,
    pub incoming: Mutex<mpsc::Receiver<MediaResult<PairingMessage>>>,
    pub reader: Mutex<Option<JoinHandle<()>>>,
    pub ack_evidence: Option<super::stream_ack_evidence::Capture>,
    pub lease: Arc<SessionLease>,
    pub guard: Arc<Authorization>,
    pub wire: Arc<ControlWire>,
}
pub(crate) enum StartSpec {
    Host(HostOptions),
    Client(Box<ClientStartRequest>),
}
pub(crate) struct Running {
    pub owner: Weak<Inner>,
    pub context: MediaContext,
    pub role: MediaRole,
    pub auth: Arc<Auth>,
    pub adapters: MediaAdapters,
    pub stream_adapters: StreamAdaptersV2,
    pub stream_route_validation: Option<Arc<StreamRouteValidation>>,
    pub state: Mutex<RunState>,
    pub signal: Arc<Signal>,
    pub stop_epoch: AtomicU64,
    pub callback_tx: mpsc::SyncSender<super::stream_events::CallbackEnvelope>,
    pub overflow: AtomicBool,
    pub terminal: Mutex<Option<super::stream_events::CallbackEnvelope>>,
    pub stream_terminal: Mutex<Option<super::stream_events::CallbackEnvelope>>,
    pub worker: Mutex<Option<JoinHandle<()>>>,
    pub io_gate: Mutex<()>,
}
pub(crate) struct RunState {
    pub snapshot: MediaSnapshot,
    pub stream: super::stream_state::StreamState,
    pub operations: HashMap<OperationId, OperationSnapshot>,
    pub route: Option<Arc<RouteLease>>,
    pub hold: Option<Box<dyn PlatformHold>>,
    pub stop: Option<(OperationId, StopReason)>,
    pub attempt: Option<super::pairing::Attempt>,
    pub last_presented: Option<u64>,
    pub last_decoded: Option<u64>,
    pub backend_stopped: bool,
    pub route_closed: bool,
}
impl MediaManager {
    pub fn new(platform: Arc<dyn PlatformAccess>) -> Self {
        Self {
            inner: Arc::new(Inner {
                adapters: Mutex::new(MediaAdapters::default()),
                stream_adapters: Mutex::new(StreamAdaptersV2::default()),
                stream_route_validation: Mutex::new(None),
                platform,
                auth: Mutex::new(None),
                sessions: Mutex::new(HashMap::new()),
                active: Mutex::new(None),
                events: Mutex::new(Journal::default()),
                closed: AtomicBool::new(false),
                retiring: Mutex::new(None),
            }),
        }
    }
    pub fn configure(&self, adapters: MediaAdapters) -> MediaResult<()> {
        self.finish_retirement()?;
        let active = self.inner.active.lock().unwrap();
        if active.is_some() || self.inner.closed.load(Ordering::Acquire) {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Request,
                "媒体会话仍占用资源",
            ));
        }
        if self
            .inner
            .auth
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|a| a.lease.validate().is_err() && !a.retired.load(Ordering::Acquire))
        {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Stop,
                "失效媒体授权仍需完成回收",
            ));
        }
        if adapters.host.is_some()
            && (adapters.host_hooks.is_none() || adapters.host_base_port.is_none())
        {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::HostPrepare,
                "host必须提供路由绑定、完成通知和本机端口配置",
            ));
        }
        if let Some(base) = adapters.host_base_port {
            ChannelPorts::from_base(base)?;
        }
        *self.inner.adapters.lock().unwrap() = adapters;
        Ok(())
    }
    /// 与原 host/client/route/factory 使用同一 Arc；旧构造默认不启用扩展。
    pub fn configure_stream_v2(&self, adapters: StreamAdaptersV2) -> MediaResult<()> {
        self.finish_retirement()?;
        let active = self.inner.active.lock().unwrap();
        if active.is_some() || self.inner.closed.load(Ordering::Acquire) {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Request,
                "媒体活动中不能替换流适配器",
            ));
        }
        if self
            .inner
            .auth
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|a| a.lease.validate().is_err() && !a.retired.load(Ordering::Acquire))
        {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Stop,
                "旧媒体授权尚未完成回收",
            ));
        }
        *self.inner.stream_adapters.lock().unwrap() = adapters;
        Ok(())
    }
    pub fn configure_stream_route_validation(
        &self,
        validation: Arc<StreamRouteValidation>,
    ) -> MediaResult<()> {
        self.finish_retirement()?;
        let active = self.inner.active.lock().unwrap();
        if active.is_some() || self.inner.closed.load(Ordering::Acquire) {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Request,
                "媒体活动中不能替换路径检查",
            ));
        }
        *self.inner.stream_route_validation.lock().unwrap() = Some(validation);
        Ok(())
    }
    /// 返回02唯一的入站流/DATAGRAM读者；可信控制读者从授权开始持有到停止join。
    pub fn authorize(&self, approved: ApprovedMedia) -> MediaResult<RouteTransport> {
        let (lease, guard, wire, route, role) = approved.split();
        self.authorize_parts(lease, guard, wire, role, RouteKind::Quic)?;
        Ok(route)
    }
    pub(crate) fn authorize_tailnet(
        &self,
        session: Arc<crate::tailnet_media::session::Session>,
        reader: crate::tailnet_media::wire::Reader,
    ) -> MediaResult<Arc<SessionLease>> {
        let guard = Arc::new(Authorization::tailnet(session.clone()));
        let lease = Arc::new(SessionLease::from_authenticated(
            session.descriptor(),
            guard.clone(),
        )?);
        let wire = Arc::new(ControlWire::tailnet(
            crate::tailnet_media::control::Control::new(session.clone(), reader),
        ));
        self.authorize_parts(lease.clone(), guard, wire, session.role, RouteKind::Tailnet)?;
        Ok(lease)
    }
    fn authorize_parts(
        &self,
        lease: Arc<SessionLease>,
        guard: Arc<Authorization>,
        wire: Arc<ControlWire>,
        role: MediaRole,
        kind: RouteKind,
    ) -> MediaResult<()> {
        if let Err(error) = self.finish_retirement().and_then(|_| lease.validate()) {
            guard.cancel();
            return Err(error);
        }
        let active = self.inner.active.lock().unwrap();
        if active.is_some() || self.inner.closed.load(Ordering::Acquire) {
            guard.cancel();
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Authorization,
                "请先完成旧媒体会话停止",
            ));
        }
        let mut auth = self.inner.auth.lock().unwrap();
        if auth.as_ref().is_some_and(|a| a.lease.validate().is_ok()) {
            guard.cancel();
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Authorization,
                "已有有效媒体授权",
            ));
        }
        if let Some(previous) = auth.as_ref() {
            if !previous.retired.load(Ordering::Acquire) {
                guard.cancel();
                return Err(failure(
                    MediaErrorCode::Busy,
                    MediaStage::Stop,
                    "旧媒体授权尚未完成回收",
                ));
            }
            let mut adapters = self.inner.adapters.lock().unwrap();
            adapters.route = None;
            adapters.close_transport = None;
            self.inner.stream_route_validation.lock().unwrap().take();
        }
        let (messages, incoming) = mpsc::sync_channel(8);
        let (stream_messages, stream_incoming) = mpsc::sync_channel(16);
        let ack_evidence =
            super::stream_ack_evidence::Capture::from_env(&lease, role, wire.profile, kind);
        let approved = Arc::new(Auth {
            retired: AtomicBool::new(false),
            ack_evidence,
            features: Mutex::new(super::stream_features::FeatureState::default()),
            stream_incoming: Mutex::new(stream_incoming),
            lease,
            guard,
            wire,
            role,
            kind,
            remote_offer: Mutex::new(None),
            incoming: Mutex::new(incoming),
            reader: Mutex::new(None),
        });
        let reading = approved.clone();
        let join = std::thread::Builder::new()
            .name("oreach-media-control".into())
            .spawn(move || super::control_reader::read(reading, messages, stream_messages))
            .map_err(|_| {
                approved.guard.cancel();
                failure(
                    MediaErrorCode::Io,
                    MediaStage::Authorization,
                    "无法启动媒体控制读者",
                )
            })?;
        *approved.reader.lock().unwrap() = Some(join);
        *auth = Some(approved);
        Ok(())
    }
    pub fn received_offer(&self) -> MediaResult<MediaOffer> {
        let auth = self.inner.auth.lock().unwrap().clone().ok_or_else(|| {
            failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "尚未授权媒体会话",
            )
        })?;
        auth.lease.validate()?;
        let offer = auth.remote_offer.lock().unwrap().clone();
        offer.ok_or_else(|| {
            failure(
                MediaErrorCode::InvalidState,
                MediaStage::HostPrepare,
                "尚未收到可信host offer",
            )
        })
    }
    pub fn pairing_control(&self) -> Arc<dyn PairingControl> {
        Arc::new(super::pairing::Control {
            owner: Arc::downgrade(&self.inner),
        })
    }
    pub fn capabilities(&self) -> MediaCapabilities {
        let a = self.inner.adapters.lock().unwrap().clone();
        let offer = self.received_offer().ok();
        MediaCapabilities {
            schema_version: SchemaVersion,
            host: a
                .host
                .as_ref()
                .map(|b| b.capabilities())
                .unwrap_or_else(super::dependencies::unavailable),
            client: a
                .client
                .as_ref()
                .map(|b| {
                    let Some(offer) = &offer else {
                        return b.capabilities();
                    };
                    let mut caps = b.capabilities();
                    let mut sizes = std::collections::BTreeSet::from([(1280, 720)]);
                    for c in offer
                        .codecs
                        .iter()
                        .filter(|c| c.codec == VideoCodec::H264)
                        .take(65)
                    {
                        let size = (c.max_width, c.max_height);
                        if !(1..=8192).contains(&size.0)
                            || !(1..=8192).contains(&size.1)
                            || !sizes.insert(size)
                        {
                            continue;
                        }
                        let actual = b.capabilities_for_size(size.0, size.1);
                        if actual.available {
                            if !caps.available {
                                caps = actual;
                            } else {
                                for codec in actual.codecs {
                                    if !caps.codecs.contains(&codec) {
                                        caps.codecs.push(codec);
                                    }
                                }
                            }
                        }
                    }
                    caps
                })
                .unwrap_or_else(super::dependencies::unavailable),
            routes: if a.route.is_some() {
                a.route_kinds
            } else {
                vec![]
            },
        }
    }
    pub fn platform_lost(&self, surface: Option<SurfaceId>, capture: Option<CaptureId>) {
        let runs: Vec<_> = self
            .inner
            .sessions
            .lock()
            .unwrap()
            .values()
            .cloned()
            .collect();
        for run in runs {
            let matches = {
                let state = run.state.lock().unwrap();
                state.snapshot.phase != MediaPhase::Closed
                    && state.hold.is_some()
                    && (surface.is_some() && run.role == MediaRole::Client
                        || capture.is_some() && run.role == MediaRole::Host)
                    && state
                        .hold
                        .as_ref()
                        .is_some_and(|hold| hold.validate().is_err())
            };
            if matches {
                let _ = run.request_stop(if surface.is_some() {
                    StopReason::SurfaceLost
                } else {
                    StopReason::CaptureRevoked
                });
            }
        }
    }
    pub fn shutdown(&self) -> MediaResult<()> {
        self.inner.closed.store(true, Ordering::Release);
        self.finish_retirement()?;
        let runs: Vec<_> = self
            .inner
            .sessions
            .lock()
            .unwrap()
            .values()
            .cloned()
            .collect();
        for run in &runs {
            run.request_stop(StopReason::Shutdown)?;
        }
        // 不持有管理器全局锁等待join；失败保留句柄和平台pin，下次可重试。
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        for run in runs {
            loop {
                let phase = run.state.lock().unwrap().snapshot.phase;
                if phase == MediaPhase::Closed {
                    break;
                }
                if std::time::Instant::now() >= deadline {
                    return Err(failure(
                        MediaErrorCode::Timeout,
                        MediaStage::Stop,
                        "媒体仍在回收，请重试关闭",
                    ));
                }
                std::thread::sleep(std::time::Duration::from_millis(5));
            }
            if let Some(join) = run.worker.lock().unwrap().take() {
                join.join().map_err(|_| {
                    failure(
                        MediaErrorCode::Internal,
                        MediaStage::Stop,
                        "媒体管理线程异常",
                    )
                })?;
            }
        }
        let auth = self.inner.auth.lock().unwrap().clone();
        if let Some(auth) = auth {
            if !auth.retired.load(Ordering::Acquire) {
                self.close_idle(&auth)?;
            }
            self.inner.auth.lock().unwrap().take();
        }
        Ok(())
    }
    pub(crate) fn lease(&self, session: &str, generation: Generation) -> MediaResult<Arc<Auth>> {
        let auth = self.inner.auth.lock().unwrap().clone().ok_or_else(|| {
            failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "尚未独立批准媒体会话",
            )
        })?;
        auth.lease.validate()?;
        if auth.lease.descriptor().id != session || auth.lease.descriptor().generation != generation
        {
            return Err(failure(
                MediaErrorCode::StaleGeneration,
                MediaStage::Authorization,
                "媒体请求与已批准会话不匹配",
            ));
        }
        Ok(auth)
    }
    pub(crate) fn target(
        &self,
        id: MediaSessionId,
        generation: Generation,
    ) -> MediaResult<Arc<Running>> {
        let run = self
            .inner
            .sessions
            .lock()
            .unwrap()
            .get(&id)
            .cloned()
            .ok_or_else(|| {
                failure(
                    MediaErrorCode::StaleHandle,
                    MediaStage::Request,
                    "媒体会话不存在",
                )
            })?;
        if run.context.generation != generation {
            return Err(failure(
                MediaErrorCode::StaleGeneration,
                MediaStage::Request,
                "媒体世代已失效",
            ));
        }
        Ok(run)
    }
}

impl BackendEvents for Running {
    fn emit(&self, context: &MediaContext, event: BackendEvent) {
        if context == &self.context && !self.signal.is_cancelled() {
            self.enqueue(super::stream_events::CallbackEnvelope::Session(event));
        }
    }
}

impl Auth {
    pub fn close(&self) -> MediaResult<()> {
        self.wire.cancel();
        self.guard.close()?;
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(2);
        loop {
            let done = self
                .reader
                .lock()
                .unwrap()
                .as_ref()
                .is_none_or(|j| j.is_finished());
            if done {
                break;
            }
            if std::time::Instant::now() >= deadline {
                return Err(failure(
                    MediaErrorCode::Busy,
                    MediaStage::Stop,
                    "控制读者仍在退出，保留所有者供重试",
                ));
            }
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
        let join = self.reader.lock().unwrap().take();
        if let Some(join) = join {
            join.join().map_err(|_| {
                failure(
                    MediaErrorCode::Internal,
                    MediaStage::Stop,
                    "媒体控制读者异常",
                )
            })?;
        }
        if let Some(evidence) = &self.ack_evidence {
            evidence.close();
        }
        Ok(())
    }
}
