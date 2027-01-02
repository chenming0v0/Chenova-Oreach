// SPDX-License-Identifier: AGPL-3.0-only
use libloading::Library;
use oreach_media_api::{native as n, *};
use std::{mem::size_of, path::Path, sync::Arc};
pub(crate) fn failure(code: MediaErrorCode, stage: MediaStage, detail: &str) -> MediaError {
    MediaError {
        code,
        stage,
        detail: detail.into(),
        retryable: false,
        upstream_code: None,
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
pub(crate) fn bytes(data: &[u8]) -> n::Bytes {
    n::Bytes {
        abi_version: 1,
        struct_size: size_of::<n::Bytes>() as u32,
        data: data.as_ptr(),
        len: data.len() as u64,
    }
}
pub(crate) fn checked(f: impl FnOnce(*mut n::Error) -> i32) -> MediaResult<()> {
    let mut detail = [0u8; 4096];
    let mut e = n::Error {
        abi_version: 1,
        struct_size: size_of::<n::Error>() as u32,
        code: 0,
        stage: 0,
        upstream_code: 0,
        has_upstream_code: 0,
        detail: buffer(&mut detail),
    };
    let rc = f(&mut e);
    if rc == n::OK {
        return Ok(());
    }
    let code = match rc {
        n::INVALID_INPUT => MediaErrorCode::InvalidInput,
        n::UNSUPPORTED => MediaErrorCode::Unsupported,
        n::BUSY => MediaErrorCode::Busy,
        n::STALE_HANDLE => MediaErrorCode::StaleHandle,
        n::INVALID_STATE => MediaErrorCode::InvalidState,
        n::CANCELLED => MediaErrorCode::Cancelled,
        n::DECODER_UNAVAILABLE => MediaErrorCode::DecoderUnavailable,
        n::AUDIO_UNAVAILABLE => MediaErrorCode::AudioUnavailable,
        n::UNAUTHORIZED => MediaErrorCode::Unauthorized,
        n::STALE_GENERATION => MediaErrorCode::StaleGeneration,
        _ => MediaErrorCode::NativeFailure,
    };
    let stage = match e.stage {
        10 => MediaStage::Decode,
        11 => MediaStage::Present,
        12 => MediaStage::Audio,
        14 => MediaStage::Stop,
        15 => MediaStage::Registry,
        _ => MediaStage::Request,
    };
    let message = if e.detail.written <= detail.len() as u64 {
        String::from_utf8_lossy(&detail[..e.detail.written as usize]).into_owned()
    } else {
        "Android native 错误详情超出缓冲区".into()
    };
    Err(MediaError {
        code,
        stage,
        detail: message,
        retryable: rc == n::BUSY,
        upstream_code: (e.has_upstream_code == 1).then_some(e.upstream_code),
    })
}
type Capabilities = unsafe extern "C" fn(*mut n::Buffer, *mut n::Error) -> i32;
type SizeCapabilities = unsafe extern "C" fn(u32, u32, *mut n::Buffer, *mut n::Error) -> i32;
type Create = unsafe extern "C" fn(
    *const n::PlatformBinding,
    *const n::Context,
    *const n::Events,
    *mut u64,
    *mut n::VideoSink,
    *mut n::AudioSink,
    *mut n::Error,
) -> i32;
type VideoCapabilitiesV1 = unsafe extern "C" fn(u64, u32, u32, u32, *mut u32, *mut n::Error) -> i32;
type VideoCapabilitiesV2 =
    unsafe extern "C" fn(u64, u32, u32, u32, *const n::Bytes, *mut u32, *mut n::Error) -> i32;
pub(crate) type Observation = unsafe extern "C" fn(u64, *mut n::Buffer, *mut n::Error) -> i32;
type Destroy = unsafe extern "C" fn(u64, *mut n::Error) -> i32;
type Options = unsafe extern "C" fn(u64, u32, *const n::Bytes, *mut n::Error) -> i32;
pub struct AndroidMediaLibrary {
    _library: Library,
    pub(crate) create: Create,
    pub(crate) destroy: Destroy,
    pub(crate) options: Options,
    pub(crate) observation: Option<Observation>,
    pub(crate) observations: std::sync::Mutex<crate::stream_observation::ObservationRegistry>,
    capabilities: Capabilities,
    size_capabilities: Option<SizeCapabilities>,
    video_capabilities_v1: Option<VideoCapabilitiesV1>,
    video_capabilities_v2: Option<VideoCapabilitiesV2>,
}
impl AndroidMediaLibrary {
    /// # Safety
    /// path 必须为可信安装包的绝对路径，先由应用调用 NativeBridge.initialize()。
    pub unsafe fn load(path: &Path) -> MediaResult<Arc<Self>> {
        if !path.is_absolute() {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "Android 媒体库需要绝对路径",
            ));
        }
        let library = Library::new(path).map_err(|_| {
            failure(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                "无法加载 Android 媒体库",
            )
        })?;
        unsafe fn symbol<T: Copy>(library: &Library, name: &[u8]) -> MediaResult<T> {
            library.get::<T>(name).map(|s| *s).map_err(|_| {
                failure(
                    MediaErrorCode::NativeFailure,
                    MediaStage::Request,
                    "Android 媒体库缺少 v1 符号",
                )
            })
        }
        Ok(Arc::new(Self {
            create: symbol(&library, b"oreach_media_android_sinks_create_v1\0")?,
            destroy: symbol(&library, b"oreach_media_android_sinks_destroy_v1\0")?,
            options: symbol(&library, b"oreach_media_android_sinks_options_v1\0")?,
            capabilities: symbol(&library, b"oreach_media_android_sinks_capabilities_v1\0")?,
            size_capabilities: library
                .get::<SizeCapabilities>(b"oreach_android_sinks_capabilities_for_size_v1\0")
                .ok()
                .map(|s| *s),
            video_capabilities_v1: library
                .get::<VideoCapabilitiesV1>(b"oreach_android_sinks_video_capabilities_v1\0")
                .ok()
                .map(|s| *s),
            video_capabilities_v2: library
                .get::<VideoCapabilitiesV2>(b"oreach_android_sinks_video_capabilities_v2\0")
                .ok()
                .map(|s| *s),
            observation: library
                .get::<Observation>(b"oreach_android_sinks_observation_v2\0")
                .ok()
                .map(|s| *s),
            observations: std::sync::Mutex::new(
                crate::stream_observation::ObservationRegistry::default(),
            ),
            _library: library,
        }))
    }
    pub(crate) fn video_capabilities(
        &self,
        handle: u64,
        width: u32,
        height: u32,
        fps: u32,
        codec: &str,
    ) -> MediaResult<u32> {
        // 兼容旧库：v1 ABI 仅允许 H.264；高级 codec 必须有显式 v2 查询。
        let mut capabilities = 0;
        if let Some(query) = self.video_capabilities_v2 {
            let codec = bytes(codec.as_bytes());
            checked(|e| unsafe {
                query(handle, width, height, fps, &codec, &mut capabilities, e)
            })?;
        } else if let Some(query) = self.video_capabilities_v1 {
            if codec != "h264" {
                return Err(failure(
                    MediaErrorCode::Unsupported,
                    MediaStage::Decode,
                    "旧 Android native library 仅支持 H.264 能力查询",
                ));
            }
            checked(|e| unsafe { query(handle, width, height, fps, &mut capabilities, e) })?;
        } else if codec != "h264" {
            return Err(failure(
                MediaErrorCode::Unsupported,
                MediaStage::Decode,
                "Android native library 缺少 codec 能力查询",
            ));
        }
        Ok(capabilities)
    }
    pub fn capabilities(&self) -> MediaResult<RoleCapabilities> {
        self.capabilities_for_size(1280, 720)
    }
    pub fn capabilities_for_size(&self, width: u32, height: u32) -> MediaResult<RoleCapabilities> {
        // 固定上限避免两次探测期间设备输出变化导致长度查询竞态。
        let mut json = vec![0; 65536];
        let mut output = buffer(&mut json);
        checked(|e| unsafe {
            match self.size_capabilities {
                Some(query) => query(width, height, &mut output, e),
                None => (self.capabilities)(&mut output, e),
            }
        })?;
        if output.written > output.capacity {
            return Err(failure(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                "能力响应超过缓冲区",
            ));
        }
        serde_json::from_slice(&json[..output.written as usize]).map_err(|_| {
            failure(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                "Android 能力不符合固定合同",
            )
        })
    }
}
