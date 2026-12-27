// SPDX-License-Identifier: AGPL-3.0-only
use libloading::Library;
use oreach_media_api::{native as n, *};
use std::{ffi::c_void, mem::size_of, path::Path, sync::Arc};

pub(crate) fn error(code: MediaErrorCode, stage: MediaStage, detail: &str) -> MediaError {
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
pub(crate) fn checked(call: impl FnOnce(*mut n::Error) -> i32) -> MediaResult<i32> {
    let mut text = [0u8; 2048];
    let mut e = n::Error {
        abi_version: 1,
        struct_size: size_of::<n::Error>() as u32,
        code: 0,
        stage: 0,
        upstream_code: 0,
        has_upstream_code: 0,
        detail: buffer(&mut text),
    };
    let rc = call(&mut e);
    if rc == n::OK || rc == n::NEED_IDR {
        return Ok(rc);
    }
    let code = match rc {
        n::INVALID_INPUT => MediaErrorCode::InvalidInput,
        n::UNSUPPORTED => MediaErrorCode::Unsupported,
        n::BUSY => MediaErrorCode::Busy,
        n::STALE_HANDLE => MediaErrorCode::StaleHandle,
        n::INVALID_STATE => MediaErrorCode::InvalidState,
        n::DECODER_UNAVAILABLE => MediaErrorCode::DecoderUnavailable,
        n::AUDIO_UNAVAILABLE => MediaErrorCode::AudioUnavailable,
        n::IO => MediaErrorCode::Io,
        n::NATIVE_FAILURE => MediaErrorCode::NativeFailure,
        _ => MediaErrorCode::Internal,
    };
    let stage = match e.stage {
        10 => MediaStage::Decode,
        11 => MediaStage::Present,
        12 => MediaStage::Audio,
        13 => MediaStage::Input,
        14 => MediaStage::Stop,
        15 => MediaStage::Registry,
        _ => MediaStage::Request,
    };
    let detail = if e.detail.written <= text.len() as u64 {
        String::from_utf8_lossy(&text[..e.detail.written as usize]).into_owned()
    } else {
        "Windows 媒体错误详情超出缓冲区".into()
    };
    Err(MediaError {
        code,
        stage,
        detail,
        retryable: false,
        upstream_code: (e.has_upstream_code == 1).then_some(e.upstream_code),
    })
}
pub(crate) type InputCallback =
    unsafe extern "C" fn(*mut c_void, *const n::Bytes, *mut n::Error) -> i32;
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
type Destroy = unsafe extern "C" fn(u64, *mut n::Error) -> i32;
type Options = unsafe extern "C" fn(
    u64,
    u32,
    u32,
    u32,
    Option<InputCallback>,
    *mut c_void,
    *mut n::Error,
) -> i32;
type Readback = unsafe extern "C" fn(u64, *const n::Bytes, *mut n::Error) -> i32;
pub(crate) type Observation = unsafe extern "C" fn(u64, *mut n::Buffer, *mut n::Error) -> i32;
type SetVolume = unsafe extern "C" fn(u64, u64, u32, *mut n::Error) -> i32;

pub struct WindowsMediaLibrary {
    _library: Library,
    pub(crate) observation: Option<Observation>,
    pub(crate) observations: crate::stream_observation::ObservationRegistry,
    pub(crate) create: Create,
    pub(crate) destroy: Destroy,
    pub(crate) options: Options,
    pub(crate) readback: Readback,
    set_volume: SetVolume,
    capabilities: Capabilities,
    size_capabilities: Option<SizeCapabilities>,
}
impl WindowsMediaLibrary {
    /// # Safety
    /// path 必须是应用包中可信 DLL 的绝对路径；构建 owner 负责同目录依赖暂存。
    pub unsafe fn load(path: &Path) -> MediaResult<Arc<Self>> {
        if !path.is_absolute() {
            return Err(error(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "媒体 DLL 必须使用绝对路径",
            ));
        }
        // Windows 不会因主 DLL 使用绝对路径而自动搜索同目录依赖。
        #[cfg(windows)]
        let library = {
            use libloading::os::windows::{
                Library, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR, LOAD_LIBRARY_SEARCH_SYSTEM32,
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
            error(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                &format!("Windows 媒体 DLL 加载失败：{detail}"),
            )
        })?;
        Ok(Arc::new(Self {
            observation: library
                .get::<Observation>(b"oreach_windows_sinks_observation_v2\0")
                .ok()
                .map(|s| *s),
            observations: Default::default(),
            create: symbol(&library, b"oreach_media_windows_sinks_create_v1\0")?,
            destroy: symbol(&library, b"oreach_media_windows_sinks_destroy_v1\0")?,
            options: symbol(&library, b"oreach_windows_sinks_options_v1\0")?,
            readback: symbol(&library, b"oreach_windows_sinks_readback_v1\0")?,
            set_volume: symbol(&library, b"oreach_windows_sinks_set_volume_v1\0")?,
            capabilities: symbol(&library, b"oreach_media_windows_sinks_capabilities_v1\0")?,
            size_capabilities: library
                .get::<SizeCapabilities>(b"oreach_windows_sinks_capabilities_for_size_v1\0")
                .ok()
                .map(|s| *s),
            _library: library,
        }))
    }
    pub(crate) fn set_volume(
        &self,
        media_id: u64,
        generation: u64,
        percent: u32,
    ) -> MediaResult<()> {
        checked(|e| unsafe { (self.set_volume)(media_id, generation, percent, e) }).map(|_| ())
    }
    pub(crate) fn observe_owner(&self, owner: u64) -> MediaResult<serde_json::Value> {
        let getter = self.observation.ok_or_else(|| {
            error(
                MediaErrorCode::Unsupported,
                MediaStage::Decode,
                "缺少流输出观察接口",
            )
        })?;
        // 固定getter快照有界；缓冲查询不触发setup或重置原生观察。
        let mut data = vec![0u8; 65536];
        let mut out = buffer(&mut data);
        checked(|e| unsafe { getter(owner, &mut out, e) })?;
        if out.written > data.len() as u64 {
            return Err(error(
                MediaErrorCode::NativeFailure,
                MediaStage::Decode,
                "流观察超出缓冲区",
            ));
        }
        serde_json::from_slice(&data[..out.written as usize]).map_err(|_| {
            error(
                MediaErrorCode::NativeFailure,
                MediaStage::Decode,
                "流观察JSON损坏",
            )
        })
    }
    pub fn capabilities(&self) -> MediaResult<RoleCapabilities> {
        self.capabilities_for_size(1280, 720)
    }
    pub fn capabilities_for_size(&self, width: u32, height: u32) -> MediaResult<RoleCapabilities> {
        let mut data = vec![0u8; 65536];
        let mut out = buffer(&mut data);
        checked(|e| unsafe {
            match self.size_capabilities {
                Some(query) => query(width, height, &mut out, e),
                None => (self.capabilities)(&mut out, e),
            }
        })?;
        if out.written > data.len() as u64 {
            return Err(error(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                "能力响应超出缓冲区",
            ));
        }
        serde_json::from_slice(&data[..out.written as usize]).map_err(|_| {
            error(
                MediaErrorCode::NativeFailure,
                MediaStage::Request,
                "能力响应不符合冻结合同",
            )
        })
    }
}
pub(crate) unsafe fn symbol<T: Copy>(lib: &Library, name: &[u8]) -> MediaResult<T> {
    lib.get::<T>(name).map(|s| *s).map_err(|_| {
        error(
            MediaErrorCode::NativeFailure,
            MediaStage::Request,
            "DLL 缺少所需媒体符号",
        )
    })
}
