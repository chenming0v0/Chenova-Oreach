// SPDX-License-Identifier: AGPL-3.0-only
#![allow(dead_code)]
use oreach_core::media::*;
use oreach_media_api::*;
use std::{
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
pub fn nz(n: u64) -> std::num::NonZeroU64 {
    std::num::NonZeroU64::new(n).unwrap()
}
pub fn err(code: MediaErrorCode) -> MediaError {
    MediaError {
        code,
        stage: MediaStage::Stop,
        detail: "受控测试故障".into(),
        retryable: true,
        upstream_code: None,
    }
}
pub fn caps() -> RoleCapabilities {
    RoleCapabilities {
        compiled: true,
        available: true,
        reason: None,
        permissions: vec![],
        max_sessions: 1,
        codecs: vec![CodecCapability {
            codec: VideoCodec::H264,
            max_width: 1280,
            max_height: 720,
            max_fps: 60,
            bit_depths: vec![8],
            hdr: false,
            hardware: false,
            implementation: "controlled-test".into(),
        }],
        input: InputCapabilities {
            relative_mouse: true,
            absolute_mouse: true,
            mouse_buttons: true,
            scroll: true,
            raw_keyboard: true,
            text: true,
            touch: false,
            tap: false,
            drag: false,
            global_back: false,
            global_home: false,
            requires_accessibility: false,
        },
        audio: AudioCapabilities {
            playback: false,
            system_capture: false,
            modes: vec![AudioMode::Muted],
            sample_rates: vec![],
        },
        displays: vec![],
    }
}
pub fn offer(context: &MediaContext, base: u16) -> MediaOffer {
    MediaOffer {
        schema_version: SchemaVersion,
        media_id: context.wire_media_id,
        session_id: context.session_id.clone(),
        generation: context.generation,
        role: MediaRole::Host,
        protocol: "gamestream".into(),
        base_port: base,
        server_certificate_sha256: "ab".repeat(32),
        app: AppSelection {
            app_id: None,
            app_name: "Desktop".into(),
        },
        display: DisplayInfo {
            display_id: "test".into(),
            name: "test".into(),
            x: 0,
            y: 0,
            width: 1280,
            height: 720,
            rotation_degrees: 0,
            scale_milli: 1000,
            virtual_display: false,
            input_mappable: true,
        },
        codecs: caps().codecs,
        input: caps().input,
        audio: caps().audio,
    }
}
pub fn cloud() {
    assert_eq!(
        std::env::var("GITHUB_ACTIONS").as_deref(),
        Ok("true"),
        "媒体测试只在真正GitHub云端运行"
    );
    assert!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref() == Ok("github-hosted"),
        "禁止本机或自托管runner"
    );
}
pub fn approved_pair() -> (ApprovedMedia, ApprovedMedia) {
    let host = ornova::Identity::generate().unwrap();
    let client = ornova::Identity::generate().unwrap();
    let host_key = host.public_key();
    let client_key = client.public_key();
    let mut listener =
        ManualMediaInvitation::create(host, "127.0.0.1:0".parse().unwrap(), None, client_key, true)
            .unwrap();
    let invite = listener.invite().unwrap();
    let join = std::thread::spawn(move || listener.accept(Duration::from_secs(10)).unwrap());
    let client = ManualMediaInvitation::connect(
        client,
        &invite,
        host_key,
        true,
        ornova::CancelHandle::new(),
        Duration::from_secs(10),
    )
    .unwrap();
    (join.join().unwrap(), client)
}
#[derive(Default)]
pub struct Platform {
    pub live: Arc<AtomicBool>,
    pub pins: Arc<AtomicUsize>,
}
impl Platform {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            live: Arc::new(AtomicBool::new(true)),
            pins: Arc::new(AtomicUsize::new(0)),
        })
    }
}
struct Hold {
    live: Arc<AtomicBool>,
    pins: Arc<AtomicUsize>,
}
impl Drop for Hold {
    fn drop(&mut self) {
        self.pins.fetch_sub(1, Ordering::SeqCst);
    }
}
impl PlatformHold for Hold {
    fn validate(&self) -> MediaResult<()> {
        if self.live.load(Ordering::SeqCst) {
            Ok(())
        } else {
            Err(err(MediaErrorCode::StaleHandle))
        }
    }
}
impl PlatformAccess for Platform {
    fn surface(&self, _: SurfaceId) -> MediaResult<Box<dyn PlatformHold>> {
        if !self.live.load(Ordering::SeqCst) {
            return Err(err(MediaErrorCode::StaleHandle));
        }
        self.pins.fetch_add(1, Ordering::SeqCst);
        Ok(Box::new(Hold {
            live: self.live.clone(),
            pins: self.pins.clone(),
        }))
    }
    fn capture(&self, _: CaptureId) -> MediaResult<Box<dyn PlatformHold>> {
        self.surface(SurfaceId(nz(1)))
    }
}
struct Resource(AtomicBool);
impl Cancellation for Resource {
    fn cancel(&self) {
        self.0.store(true, Ordering::SeqCst);
    }
    fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }
}
impl RouteResource for Resource {
    fn validate(&self, _: &RouteDescriptor) -> MediaResult<()> {
        if self.is_cancelled() {
            Err(err(MediaErrorCode::Cancelled))
        } else {
            Ok(())
        }
    }
}
#[derive(Default)]
pub struct Route {
    pub closes: AtomicUsize,
}
impl GameStreamRoute for Route {
    fn open(
        &self,
        lease: Arc<SessionLease>,
        r: RouteOpenRequest,
        _: OperationContext,
    ) -> MediaFuture<'_, Arc<RouteLease>> {
        Box::pin(async move {
            r.validate_for(&lease)?;
            Ok(Arc::new(RouteLease::new(
                RouteDescriptor {
                    schema_version: SchemaVersion,
                    route_id: RouteId(nz(1)),
                    context: r.context,
                    kind: r.kind,
                    endpoint: r.local_endpoint,
                    max_datagram_size: Some(1200),
                },
                Arc::new(Resource(AtomicBool::new(false))),
            )?))
        })
    }
    fn close(&self, r: Arc<RouteLease>) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            r.cancel();
            self.closes.fetch_add(1, Ordering::SeqCst);
            Ok(())
        })
    }
}
#[derive(Default)]
pub struct Client {
    pub callbacks: Mutex<Option<(MediaContext, Arc<dyn BackendEvents>)>>,
    pub entered: AtomicBool,
    pub wait: AtomicBool,
    pub interrupted: AtomicBool,
    pub stop_failures: AtomicUsize,
    pub stopped: AtomicUsize,
    pub batches: Mutex<Vec<Vec<InputEvent>>>,
}
impl Client {
    pub fn emit(&self, event: BackendEvent) {
        let (context, events) = self.callbacks.lock().unwrap().clone().unwrap();
        events.emit(&context, event);
    }
}
impl ClientBackend for Client {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn start(&self, r: ClientStart, op: OperationContext) -> MediaFuture<'_, MediaSessionId> {
        Box::pin(async move {
            r.validate()?;
            *self.callbacks.lock().unwrap() = Some((r.context.clone(), op.events.clone()));
            self.entered.store(true, Ordering::SeqCst);
            op.events.emit(&r.context, BackendEvent::ConnectionStarted);
            while self.wait.load(Ordering::SeqCst) && !op.cancellation.is_cancelled() {
                tokio::time::sleep(Duration::from_millis(2)).await;
            }
            if op.cancellation.is_cancelled() {
                Err(err(MediaErrorCode::Cancelled))
            } else {
                Ok(r.context.media_id)
            }
        })
    }
    fn input(&self, r: &InputBatchRequest) -> MediaResult<InputAccepted> {
        r.validate()?;
        self.batches.lock().unwrap().push(r.events.clone());
        Ok(InputAccepted {
            schema_version: SchemaVersion,
            accepted_count: r.events.len() as u32,
        })
    }
    fn interrupt(&self, _: &MediaContext) {
        self.interrupted.store(true, Ordering::SeqCst);
    }
    fn stop(&self, _: MediaContext, _: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            if self
                .stop_failures
                .fetch_update(Ordering::SeqCst, Ordering::SeqCst, |n| n.checked_sub(1))
                .is_ok()
            {
                return Err(err(MediaErrorCode::Busy));
            }
            self.stopped.fetch_add(1, Ordering::SeqCst);
            Ok(())
        })
    }
}
pub fn wait(mut check: impl FnMut() -> bool) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while !check() {
        assert!(Instant::now() < deadline, "等待状态超时");
        std::thread::sleep(Duration::from_millis(5));
    }
}
pub fn target(a: &OperationAccepted) -> MediaTarget {
    MediaTarget {
        schema_version: SchemaVersion,
        media_id: a.media_id,
        generation: a.generation,
    }
}
pub fn snapshot(m: &MediaManager, a: &OperationAccepted) -> MediaSnapshot {
    serde_json::from_str(
        &m.request(
            "media.snapshot",
            &serde_json::to_string(&target(a)).unwrap(),
        )
        .unwrap(),
    )
    .unwrap()
}
pub fn client_start(m: &MediaManager, d: &LeaseDescriptor) -> MediaResult<OperationAccepted> {
    wait(|| m.received_offer().is_ok());
    let r = ClientStartRequest {
        schema_version: SchemaVersion,
        session_id: d.id.clone(),
        generation: d.generation,
        offer: m.received_offer().unwrap(),
        surface_id: SurfaceId(nz(7)),
        options: StreamOptions {
            width: 1280,
            height: 720,
            fps: 30,
            bitrate_kbps: 5000,
            codec: VideoCodec::H264,
            bit_depth: 8,
            hdr: false,
            audio: AudioMode::Muted,
            packet_size: 1024,
        },
    };
    m.request("media.client.start", &serde_json::to_string(&r).unwrap())
        .map(|s| serde_json::from_str(&s).unwrap())
}

pub struct ReadyHost;
impl HostBackend for ReadyHost {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn prepare(&self, r: HostPrepare, _: OperationContext) -> MediaFuture<'_, HostPrepared> {
        Box::pin(async move {
            r.validate()?;
            Ok(HostPrepared {
                schema_version: SchemaVersion,
                offer: offer(&r.context, r.endpoint.base_port),
                context: r.context,
                endpoint: r.endpoint,
            })
        })
    }
    fn arm_pairing(
        &self,
        _: Arc<SessionLease>,
        _: AttemptKey,
        _: PairPrepare,
        _: OperationContext,
    ) -> MediaFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
    fn submit_pairing_pin(
        &self,
        _: Arc<SessionLease>,
        _: PairingPin,
        _: OperationContext,
    ) -> MediaFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
    fn cancel_pairing(&self, _: &AttemptKey) -> MediaResult<()> {
        Ok(())
    }
    fn interrupt(&self, _: &MediaContext) {}
    fn stop(&self, _: MediaContext, _: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
}
pub fn ready_host(approved: ApprovedMedia) -> (MediaManager, RouteTransport) {
    let descriptor = approved.descriptor().clone();
    let manager = MediaManager::new(Platform::new());
    let transport = manager.authorize(approved).unwrap();
    manager
        .configure(MediaAdapters {
            host: Some(Arc::new(ReadyHost)),
            route: Some(Arc::new(Route::default())),
            host_base_port: Some(47989),
            route_kinds: vec![RouteKind::Quic],
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(|_, route| route.validate()),
                pairing_completed: Arc::new(|_, _| Box::pin(async { Ok(()) })),
            })),
            ..Default::default()
        })
        .unwrap();
    let accepted: OperationAccepted = serde_json::from_str(
        &manager
            .request(
                "media.host.prepare",
                &serde_json::to_string(&HostPrepareRequest {
                    schema_version: SchemaVersion,
                    session_id: descriptor.id,
                    generation: descriptor.generation,
                    options: HostOptions {
                        display_id: "test".into(),
                        capture_id: None,
                        audio: AudioMode::Muted,
                        allow_input: true,
                    },
                })
                .unwrap(),
            )
            .unwrap(),
    )
    .unwrap();
    wait(|| snapshot(&manager, &accepted).operation.state == OperationState::Succeeded);
    (manager, transport)
}
