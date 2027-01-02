// SPDX-License-Identifier: AGPL-3.0-only
use libloading::Library;
use oreach_media_api::{native as n, *};
use std::mem::size_of;
use std::{
    collections::VecDeque,
    ffi::c_void,
    panic::{AssertUnwindSafe, catch_unwind},
    path::Path,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    time::Instant,
};
use zeroize::Zeroizing;

pub(crate) fn failure(code: MediaErrorCode, stage: MediaStage, detail: &str) -> MediaError {
    MediaError {
        code,
        stage,
        detail: detail.into(),
        retryable: false,
        upstream_code: None,
    }
}
pub(crate) fn bytes(data: &[u8]) -> n::Bytes {
    n::Bytes {
        abi_version: 1,
        struct_size: size_of::<n::Bytes>() as u32,
        data: data.as_ptr(),
        len: data.len() as u64,
    }
}
pub(crate) fn buffer(data: &mut [u8]) -> n::Buffer {
    n::Buffer {
        abi_version: 1,
        struct_size: size_of::<n::Buffer>() as u32,
        data: data.as_mut_ptr(),
        capacity: data.len() as u64,
        written: 0,
    }
}
fn code(c: i32) -> MediaErrorCode {
    use MediaErrorCode::*;
    match c {
        -2 => InvalidInput,
        -3 => Unsupported,
        -4 => Busy,
        -5 => Unauthorized,
        -6 => StaleGeneration,
        -7 => StaleHandle,
        -8 => InvalidState,
        -9 => PermissionDenied,
        -10 => PermissionRequired,
        -11 => CaptureUnavailable,
        -12 => DecoderUnavailable,
        -13 => AudioUnavailable,
        -14 => PortInUse,
        -15 => MtuUnsupported,
        -16 => PairingFailed,
        -17 => PairingCancelled,
        -18 => PairingAmbiguous,
        -19 => CertificateChanged,
        -20 => AppNotFound,
        -21 => Timeout,
        -22 => Cancelled,
        -23 => TransportClosed,
        -24 => QueueFull,
        -25 => NativeFailure,
        -26 => Io,
        _ => Internal,
    }
}
fn stage(s: u32) -> MediaStage {
    use MediaStage::*;
    match s {
        2 => Authorization,
        3 => Permission,
        4 => HostPrepare,
        5 => Route,
        6 => Pairing,
        7 => AppList,
        8 => Launch,
        9 => Negotiation,
        10 => Decode,
        11 => Present,
        12 => Audio,
        13 => Input,
        14 => Stop,
        15 => Registry,
        _ => Request,
    }
}
pub(crate) fn checked(f: impl FnOnce(*mut n::Error) -> i32) -> MediaResult<()> {
    let mut data = [0; 2048];
    let mut e = n::Error {
        abi_version: 1,
        struct_size: size_of::<n::Error>() as u32,
        code: 0,
        stage: 0,
        upstream_code: 0,
        has_upstream_code: 0,
        detail: buffer(&mut data),
    };
    let rc = f(&mut e);
    if rc == n::OK {
        return Ok(());
    }
    let size = (e.detail.written as usize).min(data.len());
    Err(MediaError {
        code: code(rc),
        stage: stage(e.stage),
        detail: String::from_utf8_lossy(&data[..size]).into_owned(),
        retryable: false,
        upstream_code: (e.has_upstream_code == 1).then_some(e.upstream_code),
    })
}
type Create =
    unsafe extern "C" fn(*const n::Events, *const n::SecretStore, *mut u64, *mut n::Error) -> i32;
type Configure = unsafe extern "C" fn(
    u64,
    *const n::Bytes,
    *const n::VideoSink,
    *const n::AudioSink,
    *mut n::Error,
) -> i32;
type JsonCall = unsafe extern "C" fn(u64, *const n::Bytes, *mut n::Error) -> i32;
type Simple = unsafe extern "C" fn(u64, *mut n::Error) -> i32;
type List = unsafe extern "C" fn(u64, *mut n::Buffer, *mut n::Error) -> i32;
type Input = unsafe extern "C" fn(u64, *const n::Bytes, *mut u32, *mut n::Error) -> i32;

/// 加载安装包中经过验证的媒体库；该对象持有模块直到全部句柄回收。
pub struct NativeLibrary {
    _library: Library,
    create: Create,
    configure: Configure,
    certificate: List,
    authenticate: JsonCall,
    revalidate_pairing: Option<Simple>,
    launch: JsonCall,
    list: List,
    pub(crate) start: Simple,
    input: Input,
    pub(crate) interrupt: Simple,
    pub(crate) stop: Simple,
    destroy: Simple,
    idr: Simple,
}
impl NativeLibrary {
    /// # Safety
    /// path 必须指向可信安装资源；动态库初始化代码会在当前进程执行。
    pub unsafe fn load(path: &Path) -> MediaResult<Arc<Self>> {
        if !path.is_absolute() {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "媒体库必须使用绝对路径",
            ));
        }
        // 协议 DLL 的依赖也随包放在同目录，不能依赖启动目录或 PATH。
        #[cfg(windows)]
        let library = {
            use libloading::os::windows::{
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR, LOAD_LIBRARY_SEARCH_SYSTEM32, Library,
            };
            Library::load_with_flags(
                path,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32,
            )
            .map(Into::into)
        };
        #[cfg(not(windows))]
        let library = Library::new(path);
        let library: Library = library.map_err(|cause| {
            let detail = std::error::Error::source(&cause)
                .map(|source| format!("{cause}: {source}"))
                .unwrap_or_else(|| cause.to_string());
            failure(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                &format!("媒体库加载失败：{detail}"),
            )
        })?;
        unsafe fn symbol<T: Copy>(library: &Library, name: &[u8]) -> MediaResult<T> {
            library.get::<T>(name).map(|s| *s).map_err(|_| {
                failure(
                    MediaErrorCode::NativeFailure,
                    MediaStage::Request,
                    "媒体库缺少冻结ABI符号",
                )
            })
        }
        Ok(Arc::new(Self {
            create: symbol(&library, b"oreach_media_client_create_v1\0")?,
            configure: symbol(&library, b"oreach_media_client_configure_v1\0")?,
            certificate: symbol(&library, b"oreach_media_client_certificate_v1\0")?,
            authenticate: symbol(&library, b"oreach_media_client_authenticate_v1\0")?,
            revalidate_pairing: library
                .get::<Simple>(b"oreach_media_client_revalidate_pairing_v2\0")
                .ok()
                .map(|symbol| *symbol),
            launch: symbol(&library, b"oreach_media_client_launch_v1\0")?,
            list: symbol(&library, b"oreach_media_client_list_apps_v1\0")?,
            start: symbol(&library, b"oreach_media_client_start_v1\0")?,
            input: symbol(&library, b"oreach_media_client_input_v1\0")?,
            interrupt: symbol(&library, b"oreach_media_client_interrupt_v1\0")?,
            stop: symbol(&library, b"oreach_media_client_stop_v1\0")?,
            destroy: symbol(&library, b"oreach_media_client_destroy_v1\0")?,
            idr: symbol(&library, b"oreach_media_client_request_idr_v1\0")?,
            _library: library,
        }))
    }
    pub(crate) fn supports_restart(&self) -> bool {
        self.revalidate_pairing.is_some()
    }
    pub(crate) fn create(self: &Arc<Self>, callbacks: Arc<Callbacks>) -> MediaResult<NativeClient> {
        let events = callbacks.event_table();
        let secrets = callbacks.secret_table();
        let mut handle = 0;
        checked(|e| unsafe { (self.create)(&events, &secrets, &mut handle, e) })?;
        callbacks.handle.store(handle, Ordering::Release);
        Ok(NativeClient {
            library: self.clone(),
            handle,
            callbacks,
            destroyed: false,
        })
    }
}

/// 平台实现必须持有 registry pin、sink owner 和动态库直至 close 成功。
/// # Safety
/// 回调 userdata 必须有效且支持冻结合同的并发调用；close 必须完成 destroy/join/release pin。
pub unsafe trait NativeSinkOwner: Send + Sync {
    fn video(&self) -> n::VideoSink;
    fn audio(&self) -> n::AudioSink;
    fn close(&self) -> MediaResult<()>;
}
pub trait NativeSinkFactory: Send + Sync {
    fn capabilities(&self) -> RoleCapabilities;
    fn capabilities_for_size(&self, _width: u32, _height: u32) -> RoleCapabilities {
        self.capabilities()
    }
    /// 接收真实 SurfaceId；实现必须通过本进程 registry acquire，不能把 ID 强转为指针。
    fn create(
        &self,
        surface: SurfaceId,
        context: &MediaContext,
        options: &StreamOptions,
        events: n::Events,
    ) -> MediaResult<Box<dyn NativeSinkOwner>>;
}
pub(crate) struct NativeClient {
    pub library: Arc<NativeLibrary>,
    pub handle: u64,
    pub callbacks: Arc<Callbacks>,
    destroyed: bool,
}
impl NativeClient {
    fn json<T: serde::Serialize>(&self, request: &T, call: JsonCall) -> MediaResult<()> {
        let data = Zeroizing::new(serde_json::to_vec(request).map_err(|_| {
            failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "媒体请求序列化失败",
            )
        })?);
        checked(|e| unsafe { call(self.handle, &bytes(&data), e) })
    }
    pub fn configure(
        &self,
        request: &NativeClientConfiguration,
        sinks: &dyn NativeSinkOwner,
    ) -> MediaResult<()> {
        let data = Zeroizing::new(serde_json::to_vec(request).map_err(|_| {
            failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "媒体配置序列化失败",
            )
        })?);
        checked(|e| unsafe {
            (self.library.configure)(
                self.handle,
                &bytes(&data),
                &sinks.video(),
                &sinks.audio(),
                e,
            )
        })
    }
    pub fn certificate(&self) -> MediaResult<String> {
        let mut data = vec![0; 16384];
        let mut out = buffer(&mut data);
        checked(|e| unsafe { (self.library.certificate)(self.handle, &mut out, e) })?;
        if out.written == 0 || out.written > data.len() as u64 {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Authorization,
                "客户端证书长度无效",
            ));
        }
        data.truncate(out.written as usize);
        String::from_utf8(data).map_err(|_| {
            failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Authorization,
                "客户端证书编码无效",
            )
        })
    }
    pub fn authenticate(&self, r: &NativePairRequest) -> MediaResult<()> {
        self.json(r, self.library.authenticate)
    }
    pub fn revalidate_pairing(&self) -> MediaResult<()> {
        let revalidate = self.library.revalidate_pairing.ok_or_else(|| {
            failure(
                MediaErrorCode::Unsupported,
                MediaStage::Pairing,
                "原生库缺少已有配对核验接口",
            )
        })?;
        checked(|e| unsafe { revalidate(self.handle, e) })
    }
    pub fn launch(&self, r: &NativeLaunchRequest) -> MediaResult<()> {
        self.json(r, self.library.launch)
    }
    pub fn list(&self) -> MediaResult<ListAppsResponse> {
        let mut b = buffer(&mut []);
        let rc = unsafe { (self.library.list)(self.handle, &mut b, std::ptr::null_mut()) };
        if rc != n::BUFFER_TOO_SMALL && rc != n::OK {
            return Err(failure(
                code(rc),
                MediaStage::AppList,
                "读取应用列表长度失败",
            ));
        }
        if b.written > 65536 {
            return Err(failure(
                MediaErrorCode::NativeFailure,
                MediaStage::AppList,
                "应用列表过大",
            ));
        }
        let mut data = vec![0; b.written as usize];
        b = buffer(&mut data);
        checked(|e| unsafe { (self.library.list)(self.handle, &mut b, e) })?;
        data.truncate(b.written as usize);
        serde_json::from_slice(&data).map_err(|_| {
            failure(
                MediaErrorCode::NativeFailure,
                MediaStage::AppList,
                "应用列表不符合冻结合同",
            )
        })
    }
    pub fn input(&self, r: &InputBatchRequest) -> MediaResult<InputAccepted> {
        r.validate()?;
        let data = Zeroizing::new(serde_json::to_vec(r).map_err(|_| {
            failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Input,
                "输入序列化失败",
            )
        })?);
        let mut count = 0;
        checked(|e| unsafe { (self.library.input)(self.handle, &bytes(&data), &mut count, e) })?;
        Ok(InputAccepted {
            schema_version: SchemaVersion,
            accepted_count: count,
        })
    }
    pub fn destroy(&mut self) -> MediaResult<()> {
        if !self.destroyed {
            checked(|e| unsafe { (self.library.destroy)(self.handle, e) })?;
            self.callbacks.handle.store(0, Ordering::Release);
            self.destroyed = true;
        }
        Ok(())
    }
}

#[derive(Clone, Copy)]
struct PresentedInterval {
    started_us: u64,
    ended_us: u64,
    frame_gaps: u64,
    received_at: Instant,
}

/// Bounded rolling measurement built only from native true-frame presentation callbacks.
#[derive(Default)]
pub(crate) struct PresentationWindow {
    samples: VecDeque<PresentedInterval>,
    last_frame_index: Option<u64>,
    last_presented_us: Option<u64>,
}
impl PresentationWindow {
    const WINDOW_US: u64 = 2_000_000;
    const MAX_INTERVALS: usize = 240;

    fn record(&mut self, frame_index: u64, presented_us: u64) {
        if presented_us == 0 {
            return;
        }
        if let (Some(last_index), Some(last_us)) = (self.last_frame_index, self.last_presented_us) {
            // Ignore duplicate/reordered event identities instead of turning repeats into source frames.
            if frame_index <= last_index || presented_us <= last_us {
                return;
            }
            let received_at = Instant::now();
            self.samples.push_back(PresentedInterval {
                started_us: last_us,
                ended_us: presented_us,
                frame_gaps: frame_index.saturating_sub(last_index).saturating_sub(1),
                received_at,
            });
            self.prune(received_at);
        }
        self.last_frame_index = Some(frame_index);
        self.last_presented_us = Some(presented_us);
    }

    fn prune(&mut self, now: Instant) {
        while self.samples.front().is_some_and(|sample| {
            now.saturating_duration_since(sample.received_at)
                .as_micros()
                > Self::WINDOW_US as u128
        }) {
            self.samples.pop_front();
        }
        while self.samples.len() > Self::MAX_INTERVALS {
            self.samples.pop_front();
        }
    }

    fn snapshot(&mut self) -> Option<PresentationTimingStatistics> {
        let now = Instant::now();
        self.prune(now);
        if self.samples.is_empty() {
            return None;
        }
        let mut intervals: Vec<u64> = self
            .samples
            .iter()
            .map(|sample| sample.ended_us.saturating_sub(sample.started_us))
            .collect();
        intervals.sort_unstable();
        let percentile = |percent: usize| {
            let rank = (percent * intervals.len() + 99) / 100;
            intervals[rank.max(1).min(intervals.len()) - 1]
        };
        let latest = self.samples.back()?;
        let now_us = latest.ended_us.saturating_add(
            now.saturating_duration_since(latest.received_at)
                .as_micros()
                .min(u64::MAX as u128) as u64,
        );
        Some(PresentationTimingStatistics {
            window_start_us: now_us.saturating_sub(Self::WINDOW_US),
            window_end_us: now_us,
            interval_count: intervals.len() as u64,
            p50_interval_us: percentile(50),
            p95_interval_us: percentile(95),
            p99_interval_us: percentile(99),
            max_interval_us: *intervals.last()?,
            stall_over_100ms: self
                .samples
                .iter()
                .filter(|sample| sample.ended_us.saturating_sub(sample.started_us) > 100_000)
                .count() as u64,
            source_frame_index_gaps: self.samples.iter().fold(0u64, |total, sample| {
                total.saturating_add(sample.frame_gaps)
            }),
        })
    }
}

pub(crate) struct Callbacks {
    pub context: MediaContext,
    pub events: Arc<dyn BackendEvents>,
    pub store: Arc<dyn PairingSecretStore>,
    pub library: Arc<NativeLibrary>,
    pub handle: AtomicU64,
    pub terminal: AtomicBool,
    pub presentation_timing: Mutex<PresentationWindow>,
}
impl Callbacks {
    pub fn event_table(&self) -> n::Events {
        n::Events {
            abi_version: 1,
            struct_size: size_of::<n::Events>() as u32,
            userdata: self as *const Self as *mut c_void,
            on_event: Some(on_event),
        }
    }
    fn secret_table(&self) -> n::SecretStore {
        n::SecretStore {
            abi_version: 1,
            struct_size: size_of::<n::SecretStore>() as u32,
            userdata: self as *const Self as *mut c_void,
            read: Some(secret_read),
            write: Some(secret_write),
            remove: Some(secret_remove),
        }
    }
}
unsafe fn slice<'a>(b: *const n::Bytes) -> Result<&'a [u8], i32> {
    let b = b.as_ref().ok_or(n::INVALID_INPUT)?;
    if b.abi_version != 1
        || b.struct_size != size_of::<n::Bytes>() as u32
        || b.len > 65536
        || (b.len > 0 && b.data.is_null())
    {
        return Err(n::INVALID_INPUT);
    }
    Ok(if b.len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(b.data, b.len as usize)
    })
}
unsafe extern "C" fn on_event(user: *mut c_void, event: *const n::Event) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let c = &*(user as *const Callbacks);
        let Some(e) = event.as_ref() else { return };
        if e.abi_version != 1
            || e.struct_size != size_of::<n::Event>() as u32
            || e.context.media_id != c.context.media_id.0.get()
            || e.context.wire_media_id != c.context.wire_media_id.0.get()
            || e.context.generation != c.context.generation.0.get()
        {
            return;
        }
        let Ok(payload) = slice(&e.payload) else {
            return;
        };
        if matches!(e.kind, n::EVENT_ERROR | n::EVENT_STOP_REQUESTED) {
            c.terminal.store(true, Ordering::Release);
        }
        if e.kind == n::EVENT_FRAME_PRESENTED {
            if let Ok(mut timing) = c.presentation_timing.lock() {
                timing.record(e.frame_index, e.monotonic_us);
            }
        }
        let result = match e.kind {
            n::EVENT_CONNECTION_STARTED => Some(BackendEvent::ConnectionStarted),
            n::EVENT_IDR_REQUESTED => {
                let h = c.handle.load(Ordering::Acquire);
                if h != 0 {
                    (c.library.idr)(h, std::ptr::null_mut());
                }
                Some(BackendEvent::IdrRequested)
            }
            n::EVENT_FRAME_DECODED => Some(BackendEvent::FrameDecoded {
                frame_index: e.frame_index,
                pts_us: e.pts_us,
            }),
            n::EVENT_FRAME_PRESENTED => Some(BackendEvent::FramePresented {
                frame_index: e.frame_index,
                pts_us: e.pts_us,
                monotonic_us: e.monotonic_us,
            }),
            n::EVENT_AUDIO_PLAYED => Some(BackendEvent::AudioPlayed {
                cumulative_frames: e.value,
                monotonic_us: e.monotonic_us,
            }),
            n::EVENT_STATISTICS => serde_json::from_slice::<serde_json::Value>(payload)
                .ok()
                .and_then(|mut value| {
                    if let Ok(mut timing) = c.presentation_timing.lock() {
                        if let Some(snapshot) = timing.snapshot() {
                            if let Ok(encoded) = serde_json::to_value(snapshot) {
                                value
                                    .as_object_mut()?
                                    .insert("presentation_timing".into(), encoded);
                            }
                        } else if let Some(object) = value.as_object_mut() {
                            object.remove("presentation_timing");
                        }
                    }
                    serde_json::from_value(value).ok()
                })
                .map(BackendEvent::Statistics),
            n::EVENT_ERROR => serde_json::from_slice::<RequestFailure>(payload)
                .ok()
                .map(|r| BackendEvent::Error(r.error)),
            n::EVENT_STOP_REQUESTED => serde_json::from_slice(payload)
                .ok()
                .map(BackendEvent::StopRequested),
            n::EVENT_PAIRING_VERIFIED => serde_json::from_slice::<NativeAttemptRequest>(payload)
                .ok()
                .map(|r| BackendEvent::PairingVerified {
                    attempt_id: r.attempt.attempt_id,
                    result: if e.status == 0 {
                        Ok(())
                    } else {
                        Err(failure(
                            code(e.status),
                            MediaStage::Pairing,
                            "原生配对验证失败",
                        ))
                    },
                }),
            _ => None,
        };
        if let Some(result) = result {
            c.events.emit(&c.context, result);
        }
    }));
}
unsafe fn key<'a>(b: *const n::Bytes) -> Result<&'a str, i32> {
    std::str::from_utf8(slice(b)?).map_err(|_| n::INVALID_INPUT)
}
unsafe extern "C" fn secret_read(
    user: *mut c_void,
    k: *const n::Bytes,
    out: *mut n::Buffer,
    _: *mut n::Error,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| -> Result<i32, i32> {
        let c = &*(user as *const Callbacks);
        let k = key(k)?;
        let o = out.as_mut().ok_or(n::INVALID_INPUT)?;
        if o.abi_version != 1
            || o.struct_size != size_of::<n::Buffer>() as u32
            || (o.capacity > 0 && o.data.is_null())
        {
            return Err(n::INVALID_INPUT);
        }
        let Some(data) = c.store.read(k).map_err(|_| n::IO)? else {
            return Ok(n::NOT_FOUND);
        };
        o.written = data.len() as u64;
        if o.capacity < o.written {
            return Ok(n::BUFFER_TOO_SMALL);
        };
        if !data.is_empty() {
            std::ptr::copy_nonoverlapping(data.as_ptr(), o.data, data.len());
        }
        Ok(n::OK)
    }))
    .unwrap_or(Err(n::INTERNAL))
    .unwrap_or_else(|e| e)
}
unsafe extern "C" fn secret_write(
    user: *mut c_void,
    k: *const n::Bytes,
    value: *const n::Bytes,
    _: *mut n::Error,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| -> Result<i32, i32> {
        let c = &*(user as *const Callbacks);
        c.store.write(key(k)?, slice(value)?).map_err(|_| n::IO)?;
        Ok(0)
    }))
    .unwrap_or(Err(n::INTERNAL))
    .unwrap_or_else(|e| e)
}
unsafe extern "C" fn secret_remove(user: *mut c_void, k: *const n::Bytes, _: *mut n::Error) -> i32 {
    catch_unwind(AssertUnwindSafe(|| -> Result<i32, i32> {
        let c = &*(user as *const Callbacks);
        c.store.remove(key(k)?).map_err(|_| n::IO)?;
        Ok(0)
    }))
    .unwrap_or(Err(n::INTERNAL))
    .unwrap_or_else(|e| e)
}
