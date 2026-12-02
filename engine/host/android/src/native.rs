// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::{native as abi, *};
use serde::{de::DeserializeOwned, Serialize};
use std::{mem::size_of, ptr};
use zeroize::Zeroizing;

pub fn error(code: MediaErrorCode, stage: MediaStage, detail: impl Into<String>) -> MediaError {
    MediaError {
        code,
        stage,
        detail: detail.into(),
        retryable: true,
        upstream_code: None,
    }
}
pub fn invoke(call: impl FnOnce(*mut abi::Error) -> i32) -> MediaResult<()> {
    let mut detail = [0u8; 512];
    let mut native = abi::Error {
        abi_version: 1,
        struct_size: size_of::<abi::Error>() as u32,
        code: 0,
        stage: 0,
        upstream_code: 0,
        has_upstream_code: 0,
        detail: abi::Buffer {
            abi_version: 1,
            struct_size: size_of::<abi::Buffer>() as u32,
            data: detail.as_mut_ptr(),
            capacity: detail.len() as u64,
            written: 0,
        },
    };
    let result = call(&mut native);
    if result == abi::OK {
        return Ok(());
    }
    let code = match result {
        -2 => MediaErrorCode::InvalidInput,
        -3 => MediaErrorCode::Unsupported,
        -4 => MediaErrorCode::Busy,
        -5 => MediaErrorCode::Unauthorized,
        -6 => MediaErrorCode::StaleGeneration,
        -7 => MediaErrorCode::StaleHandle,
        -8 => MediaErrorCode::InvalidState,
        -9 => MediaErrorCode::PermissionDenied,
        -10 => MediaErrorCode::PermissionRequired,
        -11 => MediaErrorCode::CaptureUnavailable,
        -13 => MediaErrorCode::AudioUnavailable,
        -14 => MediaErrorCode::PortInUse,
        -16 => MediaErrorCode::PairingFailed,
        -17 => MediaErrorCode::PairingCancelled,
        -18 => MediaErrorCode::PairingAmbiguous,
        -21 => MediaErrorCode::Timeout,
        -22 => MediaErrorCode::Cancelled,
        -26 => MediaErrorCode::Io,
        _ => MediaErrorCode::NativeFailure,
    };
    let stage = match native.stage {
        2 => MediaStage::Authorization,
        3 => MediaStage::Permission,
        6 => MediaStage::Pairing,
        9 => MediaStage::Negotiation,
        10 => MediaStage::Decode,
        12 => MediaStage::Audio,
        13 => MediaStage::Input,
        14 => MediaStage::Stop,
        15 => MediaStage::Registry,
        _ => MediaStage::HostPrepare,
    };
    Err(error(
        code,
        stage,
        String::from_utf8_lossy(&detail[..(native.detail.written as usize).min(detail.len())])
            .into_owned(),
    ))
}
pub fn json_call<T: Serialize>(
    value: &T,
    call: impl FnOnce(*const abi::Bytes, *mut abi::Error) -> i32,
) -> MediaResult<()> {
    let bytes = Zeroizing::new(serde_json::to_vec(value).map_err(|_| {
        error(
            MediaErrorCode::InvalidInput,
            MediaStage::Request,
            "媒体请求序列化失败",
        )
    })?);
    let view = abi::Bytes {
        abi_version: 1,
        struct_size: size_of::<abi::Bytes>() as u32,
        data: bytes.as_ptr(),
        len: bytes.len() as u64,
    };
    invoke(|err| call(&view, err))
}
pub fn json_output<T: DeserializeOwned>(
    call: impl Fn(*mut abi::Buffer, *mut abi::Error) -> i32,
) -> MediaResult<T> {
    let mut bytes = vec![0u8; 65536];
    let mut buffer = abi::Buffer {
        abi_version: 1,
        struct_size: size_of::<abi::Buffer>() as u32,
        data: bytes.as_mut_ptr(),
        capacity: bytes.len() as u64,
        written: 0,
    };
    invoke(|err| call(&mut buffer, err))?;
    if buffer.written > bytes.len() as u64 {
        return Err(error(
            MediaErrorCode::NativeFailure,
            MediaStage::HostPrepare,
            "原生 JSON 超出容量",
        ));
    }
    serde_json::from_slice(&bytes[..buffer.written as usize]).map_err(|_| {
        error(
            MediaErrorCode::NativeFailure,
            MediaStage::HostPrepare,
            "原生媒体返回不符合合同",
        )
    })
}
pub struct CapturePin {
    token: u64,
    pin: u64,
    pub binding: abi::PlatformBinding,
}
// JavaVM/GlobalRef 由 registry pin 保活，线程经 AttachCurrentThread 访问。
unsafe impl Send for CapturePin {}
impl CapturePin {
    pub fn acquire(token: u64, capture: CaptureId) -> MediaResult<Self> {
        let mut pin = 0;
        let mut binding = abi::PlatformBinding {
            abi_version: 1,
            struct_size: size_of::<abi::PlatformBinding>() as u32,
            kind: 0,
            reserved: 0,
            native_object: ptr::null_mut(),
            java_vm: ptr::null_mut(),
            java_global_ref: ptr::null_mut(),
        };
        invoke(|err| unsafe {
            abi::oreach_media_acquire_capture_v1(
                token,
                capture.0.get(),
                &mut pin,
                &mut binding,
                err,
            )
        })?;
        Ok(Self {
            token,
            pin,
            binding,
        })
    }
}
impl Drop for CapturePin {
    fn drop(&mut self) {
        let _ = invoke(|err| unsafe {
            abi::oreach_media_release_platform_pin_v1(self.token, self.pin, err)
        });
    }
}

// 私有扩展独立于冻结v1 ABI；旧安装包缺符号时保持普通启动能力。
pub(crate) type StreamCommand =
    unsafe extern "C" fn(u64, *const abi::Bytes, *mut abi::Buffer, *mut abi::Error) -> i32;
pub(crate) fn stream_command_symbol() -> Option<StreamCommand> {
    use std::sync::OnceLock;
    #[link(name = "dl")]
    extern "C" {
        fn dlopen(name: *const core::ffi::c_char, flags: i32) -> *mut core::ffi::c_void;
        fn dlsym(
            handle: *mut core::ffi::c_void,
            name: *const core::ffi::c_char,
        ) -> *mut core::ffi::c_void;
        fn dlclose(handle: *mut core::ffi::c_void) -> i32;
    }
    static COMMAND: OnceLock<Option<StreamCommand>> = OnceLock::new();
    *COMMAND.get_or_init(|| unsafe {
        // host DSO同时由v1链接依赖保活；NOLOAD避免加载第二份实现。
        let library = dlopen(b"liboreach_android_host.so\0".as_ptr().cast(), 2 | 4);
        if library.is_null() {
            return None;
        }
        let symbol = dlsym(
            library,
            b"oreach_android_host_stream_command_v2\0".as_ptr().cast(),
        );
        dlclose(library);
        if symbol.is_null() {
            None
        } else {
            Some(std::mem::transmute::<*mut core::ffi::c_void, StreamCommand>(symbol))
        }
    })
}
pub(crate) fn stream_command(
    handle: u64,
    request: &serde_json::Value,
) -> MediaResult<serde_json::Value> {
    let command = stream_command_symbol().ok_or_else(|| {
        error(
            MediaErrorCode::Unsupported,
            MediaStage::Negotiation,
            "Android host缺少流切换v2扩展",
        )
    })?;
    let data = serde_json::to_vec(request).map_err(|_| {
        error(
            MediaErrorCode::InvalidInput,
            MediaStage::Negotiation,
            "无法序列化流命令",
        )
    })?;
    let view = abi::Bytes {
        abi_version: 1,
        struct_size: size_of::<abi::Bytes>() as u32,
        data: data.as_ptr(),
        len: data.len() as u64,
    };
    json_output(|out, err| unsafe { command(handle, &view, out, err) })
}
