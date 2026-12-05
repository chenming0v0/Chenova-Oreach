// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::{native as n, *};
use oreach_media_client::{MoonlightClient, NativeLibrary, NativeSinkFactory, NativeSinkOwner};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, HashSet},
    mem::size_of,
    num::NonZeroU64,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Arc, Mutex,
    },
    time::Duration,
};
use zeroize::Zeroizing;

pub static SERIAL: Mutex<()> = Mutex::new(());
pub fn nz(value: u64) -> NonZeroU64 {
    NonZeroU64::new(value).unwrap()
}
pub fn error(code: MediaErrorCode) -> MediaError {
    MediaError {
        code,
        stage: MediaStage::Negotiation,
        detail: "受控生命周期测试".into(),
        retryable: false,
        upstream_code: None,
    }
}
pub fn runtime() -> tokio::runtime::Runtime {
    assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
    assert_ne!(
        std::env::var("COMPUTERNAME")
            .unwrap_or_default()
            .to_lowercase(),
        "hei1491"
    );
    tokio::runtime::Builder::new_current_thread()
        .enable_time()
        .build()
        .unwrap()
}
fn bytes(data: &[u8]) -> n::Bytes {
    n::Bytes {
        abi_version: 1,
        struct_size: size_of::<n::Bytes>() as u32,
        data: data.as_ptr(),
        len: data.len() as u64,
    }
}
fn buffer(data: &mut [u8]) -> n::Buffer {
    n::Buffer {
        abi_version: 1,
        struct_size: size_of::<n::Buffer>() as u32,
        data: data.as_mut_ptr(),
        capacity: data.len() as u64,
        written: 0,
    }
}

pub struct Fixture {
    _library: libloading::Library,
    pub library: Arc<NativeLibrary>,
    command: unsafe extern "C" fn(*const n::Bytes) -> i32,
    snapshot: unsafe extern "C" fn(*mut n::Buffer) -> i32,
    sink_close: unsafe extern "C" fn(),
}
/// 断言失败也必须解除受控阻塞，避免运行时等待阻塞线程时挂起。
pub struct BlockGuard(Arc<Fixture>);
impl Drop for BlockGuard {
    fn drop(&mut self) {
        self.0.command(json!({"block": ""}));
    }
}
impl Fixture {
    pub fn block(self: &Arc<Self>, stage: &str) -> BlockGuard {
        self.command(json!({"block": stage}));
        BlockGuard(self.clone())
    }
    pub fn load(legacy: bool) -> Arc<Self> {
        let name = if legacy {
            "OREACH_RESTART_LEGACY_LIBRARY"
        } else {
            "OREACH_RESTART_MOCK_LIBRARY"
        };
        let path =
            PathBuf::from(std::env::var_os(name).expect("云端必须提供新旧ABI测试库，不得跳过"));
        assert!(path.is_absolute());
        let value = unsafe {
            let raw = libloading::Library::new(&path).unwrap();
            Self {
                command: *raw.get(b"oreach_test_restart_command\0").unwrap(),
                snapshot: *raw.get(b"oreach_test_restart_snapshot\0").unwrap(),
                sink_close: *raw.get(b"oreach_test_restart_sink_close\0").unwrap(),
                library: NativeLibrary::load(&path).unwrap(),
                _library: raw,
            }
        };
        let value = Arc::new(value);
        value.command(json!({"reset": true}));
        value
    }
    pub fn command(&self, value: Value) {
        let data = serde_json::to_vec(&value).unwrap();
        assert_eq!(unsafe { (self.command)(&bytes(&data)) }, 0);
    }
    pub fn snapshot(&self) -> Value {
        let mut data = vec![0; 65536];
        let mut out = buffer(&mut data);
        assert_eq!(unsafe { (self.snapshot)(&mut out) }, 0);
        serde_json::from_slice(&data[..out.written as usize]).unwrap()
    }
    pub fn count(&self, name: &str) -> usize {
        self.snapshot()["trace"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|entry| entry["call"] == name)
            .count()
    }
    pub async fn entered(&self, name: &str, count: usize) {
        tokio::time::timeout(Duration::from_secs(3), async {
            while self.count(name) < count {
                tokio::time::sleep(Duration::from_millis(5)).await;
            }
        })
        .await
        .expect("受控native阶段未到达");
    }
    pub fn joined(&self, expected: usize) {
        let state = self.snapshot();
        assert_eq!(state["handles"], 0);
        let order: Vec<_> = state["trace"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|entry| entry["call"].as_str())
            .filter(|name| ["stop", "sink_close", "destroy"].contains(name))
            .collect();
        assert_eq!(order, ["stop", "sink_close", "destroy"].repeat(expected));
    }
}

#[derive(Default)]
pub struct Signal(pub AtomicBool);
impl Cancellation for Signal {
    fn cancel(&self) {
        self.0.store(true, Ordering::Release);
    }
    fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
}
impl LeaseGuard for Signal {
    fn validate(&self, _: &LeaseDescriptor) -> MediaResult<()> {
        if self.is_cancelled() {
            Err(error(MediaErrorCode::Unauthorized))
        } else {
            Ok(())
        }
    }
}
impl RouteResource for Signal {
    fn validate(&self, _: &RouteDescriptor) -> MediaResult<()> {
        if self.is_cancelled() {
            Err(error(MediaErrorCode::TransportClosed))
        } else {
            Ok(())
        }
    }
}
#[derive(Default)]
pub struct Store(pub Mutex<HashMap<String, Vec<u8>>>);
impl PairingSecretStore for Store {
    fn read(&self, key: &str) -> MediaResult<Option<Zeroizing<Vec<u8>>>> {
        Ok(self.0.lock().unwrap().get(key).cloned().map(Zeroizing::new))
    }
    fn write(&self, key: &str, value: &[u8]) -> MediaResult<()> {
        self.0.lock().unwrap().insert(key.into(), value.into());
        Ok(())
    }
    fn remove(&self, key: &str) -> MediaResult<()> {
        self.0.lock().unwrap().remove(key);
        Ok(())
    }
}
#[derive(Default)]
pub struct Control(pub AtomicUsize, Mutex<HashSet<String>>);
impl PairingControl for Control {
    fn send(&self, _: Arc<SessionLease>, message: PairingMessage) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            if matches!(message.payload, PairingPayload::Prepare { .. }) {
                // 同批准只能准备一次；普通新批准拥有独立的配对 attempt。
                if !self.1.lock().unwrap().insert(message.session_id) {
                    return Err(error(MediaErrorCode::Busy));
                }
                self.0.fetch_add(1, Ordering::AcqRel);
            }
            Ok(())
        })
    }
    fn recv(
        &self,
        _: Arc<SessionLease>,
        context: MediaContext,
        attempt_id: String,
        _: Arc<dyn Cancellation>,
    ) -> MediaFuture<'_, PairingMessage> {
        Box::pin(async move {
            Ok(PairingMessage {
                schema_version: SchemaVersion,
                session_id: context.session_id,
                media_id: context.wire_media_id,
                generation: context.generation,
                attempt_id,
                payload: PairingPayload::Armed {
                    server_certificate: "test-host-certificate".into(),
                },
            })
        })
    }
}
#[derive(Default)]
pub struct Events(pub Mutex<Vec<BackendEvent>>);
impl BackendEvents for Events {
    fn emit(&self, _: &MediaContext, event: BackendEvent) {
        self.0.lock().unwrap().push(event);
    }
}
pub struct Operation {
    pub context: OperationContext,
    pub signal: Arc<Signal>,
    pub events: Arc<Events>,
}
pub fn operation(id: u64) -> Operation {
    let signal = Arc::new(Signal::default());
    let events = Arc::new(Events::default());
    Operation {
        context: OperationContext {
            operation_id: OperationId(nz(id)),
            cancellation: signal.clone(),
            events: events.clone(),
        },
        signal,
        events,
    }
}

pub fn caps() -> RoleCapabilities {
    serde_json::from_value(json!({
        "compiled": true, "available": true, "reason": null, "permissions": [], "max_sessions": 1,
        "codecs": [{"codec": "h264", "max_width": 1280, "max_height": 720, "max_fps": 60, "bit_depths": [8], "hdr": false, "hardware": false, "implementation": "mock"}],
        "input": {"relative_mouse": false, "absolute_mouse": false, "mouse_buttons": false, "scroll": false, "raw_keyboard": false, "text": false, "touch": false, "tap": false, "drag": false, "global_back": false, "global_home": false, "requires_accessibility": false},
        "audio": {"playback": false, "system_capture": false, "modes": ["muted"], "sample_rates": []}, "displays": []
    })).unwrap()
}
pub struct Factory {
    pub fixture: Arc<Fixture>,
    pub live: AtomicBool,
    pub fail_close: Arc<AtomicBool>,
    pub calls: Mutex<Vec<(SurfaceId, MediaContext, StreamOptions)>>,
}
struct Sink {
    fixture: Arc<Fixture>,
    closed: AtomicBool,
    fail_close: Arc<AtomicBool>,
}
unsafe impl NativeSinkOwner for Sink {
    fn video(&self) -> n::VideoSink {
        unsafe { std::mem::zeroed() }
    }
    fn audio(&self) -> n::AudioSink {
        unsafe { std::mem::zeroed() }
    }
    fn close(&self) -> MediaResult<()> {
        if self.fail_close.load(Ordering::Acquire) {
            return Err(error(MediaErrorCode::Busy));
        }
        if !self.closed.swap(true, Ordering::AcqRel) {
            unsafe {
                (self.fixture.sink_close)();
            }
        }
        Ok(())
    }
}
impl NativeSinkFactory for Factory {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn create(
        &self,
        surface: SurfaceId,
        context: &MediaContext,
        options: &StreamOptions,
        _: n::Events,
    ) -> MediaResult<Box<dyn NativeSinkOwner>> {
        if !self.live.load(Ordering::Acquire) {
            return Err(error(MediaErrorCode::StaleHandle));
        }
        self.calls
            .lock()
            .unwrap()
            .push((surface, context.clone(), options.clone()));
        Ok(Box::new(Sink {
            fixture: self.fixture.clone(),
            closed: AtomicBool::new(false),
            fail_close: self.fail_close.clone(),
        }))
    }
}

pub struct Harness {
    pub fixture: Arc<Fixture>,
    pub client: MoonlightClient,
    pub control: Arc<Control>,
    pub store: Arc<Store>,
    pub factory: Arc<Factory>,
    pub lease_signal: Arc<Signal>,
    pub route_signal: Arc<Signal>,
    pub context: MediaContext,
    pub lease: Arc<SessionLease>,
    pub route: Arc<RouteLease>,
    pub offer: MediaOffer,
}
impl Harness {
    pub fn new(legacy: bool) -> Self {
        let fixture = Fixture::load(legacy);
        let control = Arc::new(Control::default());
        let store = Arc::new(Store::default());
        let factory = Arc::new(Factory {
            fixture: fixture.clone(),
            live: AtomicBool::new(true),
            fail_close: Arc::new(AtomicBool::new(false)),
            calls: Mutex::new(Vec::new()),
        });
        let client = MoonlightClient::new(
            fixture.library.clone(),
            control.clone(),
            store.clone(),
            factory.clone(),
        );
        let context = MediaContext {
            media_id: MediaSessionId(nz(9)),
            wire_media_id: WireMediaId(nz(7)),
            session_id: "cached-restart".into(),
            generation: Generation(nz(2)),
        };
        let lease_signal = Arc::new(Signal::default());
        let route_signal = Arc::new(Signal::default());
        let lease = Arc::new(
            SessionLease::from_authenticated(
                LeaseDescriptor {
                    id: context.session_id.clone(),
                    peer_device_id: "test-peer".into(),
                    generation: context.generation,
                },
                lease_signal.clone(),
            )
            .unwrap(),
        );
        let endpoint =
            LocalGameStreamEndpoint::from_base("127.0.0.1".parse().unwrap(), 47989).unwrap();
        let route = Arc::new(
            RouteLease::new(
                RouteDescriptor {
                    schema_version: SchemaVersion,
                    route_id: RouteId(nz(1)),
                    context: context.clone(),
                    kind: RouteKind::Quic,
                    endpoint,
                    max_datagram_size: Some(1200),
                },
                route_signal.clone(),
            )
            .unwrap(),
        );
        let offer = MediaOffer {
            schema_version: SchemaVersion, media_id: context.wire_media_id, session_id: context.session_id.clone(), generation: context.generation,
            role: MediaRole::Host, protocol: "gamestream".into(), base_port: 47989, server_certificate_sha256: "ab".repeat(32),
            app: AppSelection { app_id: None, app_name: "Desktop".into() },
            display: serde_json::from_value(json!({"display_id":"test", "name":"Desktop", "x":0, "y":0, "width":1280, "height":720, "rotation_degrees":0, "scale_milli":1000, "virtual_display":false, "input_mappable":true})).unwrap(),
            codecs: caps().codecs, input: caps().input, audio: caps().audio,
        };
        Self {
            fixture,
            client,
            control,
            store,
            factory,
            lease_signal,
            route_signal,
            context,
            lease,
            route,
            offer,
        }
    }
    pub fn request(&self, bitrate_kbps: u32) -> ClientStart {
        ClientStart {
            context: self.context.clone(),
            lease: self.lease.clone(),
            route: self.route.clone(),
            offer: self.offer.clone(),
            surface_id: SurfaceId(nz(5)),
            options: StreamOptions {
                width: 1280,
                height: 720,
                fps: 30,
                bitrate_kbps,
                codec: VideoCodec::H264,
                bit_depth: 8,
                hdr: false,
                audio: AudioMode::Muted,
                packet_size: 1024,
            },
        }
    }
    pub fn key(&self, revision: u64) -> StreamKey {
        StreamKey {
            context: self.context.clone(),
            request_id: Some(StreamRequestId::new(format!("{revision:032x}")).unwrap()),
            revision: nz(revision),
        }
    }
    pub async fn initial(&self) -> Operation {
        let op = operation(1);
        assert_eq!(
            self.client
                .start(self.request(8000), op.context.clone())
                .await
                .unwrap(),
            self.context.media_id
        );
        op
    }
    pub async fn stop(&self) {
        self.client
            .stop(self.context.clone(), StopReason::User)
            .await
            .unwrap();
    }
}
