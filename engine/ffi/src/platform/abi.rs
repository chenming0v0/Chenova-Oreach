// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use std::{
    mem::{align_of, size_of},
    panic::{catch_unwind, AssertUnwindSafe},
};
unsafe fn header<T>(pointer: *const T) -> Result<(), MediaError> {
    if pointer.is_null() || !(pointer as usize).is_multiple_of(align_of::<T>()) {
        return Err(error(MediaErrorCode::InvalidInput, "ABI指针为空或未对齐"));
    }
    let header = pointer.cast::<u32>();
    if *header != native::ABI_VERSION || *header.add(1) as usize != size_of::<T>() {
        return Err(error(
            MediaErrorCode::InvalidInput,
            "ABI版本或结构大小不匹配",
        ));
    }
    Ok(())
}
fn code(error: &MediaError) -> i32 {
    match error.code {
        MediaErrorCode::InvalidInput => native::INVALID_INPUT,
        MediaErrorCode::Unsupported => native::UNSUPPORTED,
        MediaErrorCode::Busy => native::BUSY,
        MediaErrorCode::Unauthorized => native::UNAUTHORIZED,
        MediaErrorCode::StaleGeneration => native::STALE_GENERATION,
        MediaErrorCode::StaleHandle => native::STALE_HANDLE,
        MediaErrorCode::InvalidState => native::INVALID_STATE,
        MediaErrorCode::PermissionDenied => native::PERMISSION_DENIED,
        MediaErrorCode::PermissionRequired => native::PERMISSION_REQUIRED,
        MediaErrorCode::CaptureUnavailable => native::CAPTURE_UNAVAILABLE,
        MediaErrorCode::DecoderUnavailable => native::DECODER_UNAVAILABLE,
        MediaErrorCode::AudioUnavailable => native::AUDIO_UNAVAILABLE,
        MediaErrorCode::PortInUse => native::PORT_IN_USE,
        MediaErrorCode::MtuUnsupported => native::MTU_UNSUPPORTED,
        MediaErrorCode::PairingFailed => native::PAIRING_FAILED,
        MediaErrorCode::PairingCancelled => native::PAIRING_CANCELLED,
        MediaErrorCode::PairingAmbiguous => native::PAIRING_AMBIGUOUS,
        MediaErrorCode::CertificateChanged => native::CERTIFICATE_CHANGED,
        MediaErrorCode::AppNotFound => native::APP_NOT_FOUND,
        MediaErrorCode::Timeout => native::TIMEOUT,
        MediaErrorCode::Cancelled => native::CANCELLED,
        MediaErrorCode::TransportClosed => native::TRANSPORT_CLOSED,
        MediaErrorCode::QueueFull => native::QUEUE_FULL,
        MediaErrorCode::NativeFailure => native::NATIVE_FAILURE,
        MediaErrorCode::Io => native::IO,
        MediaErrorCode::Internal => native::INTERNAL,
    }
}

unsafe fn result(
    error_out: *mut native::Error,
    action: impl FnOnce() -> Result<(), MediaError>,
) -> i32 {
    let result = catch_unwind(AssertUnwindSafe(action))
        .unwrap_or_else(|_| Err(error(MediaErrorCode::Internal, "平台注册内部异常")));
    let status = result.as_ref().err().map_or(native::OK, code);
    if header(error_out).is_ok() {
        let e = &mut *error_out;
        e.code = status;
        e.stage = native::STAGE_REGISTRY;
        e.upstream_code = 0;
        e.has_upstream_code = 0;
        if header(&e.detail).is_ok() {
            let bytes = result
                .as_ref()
                .err()
                .map_or(&[][..], |e| e.detail.as_bytes());
            e.detail.written = bytes.len() as u64;
            if e.detail.capacity >= bytes.len() as u64
                && !e.detail.data.is_null()
                && !bytes.is_empty()
            {
                std::ptr::copy_nonoverlapping(bytes.as_ptr(), e.detail.data, bytes.len());
            }
        }
    }
    status
}
unsafe fn output(out: *mut u64) -> Result<(), MediaError> {
    if out.is_null() || !(out as usize).is_multiple_of(align_of::<u64>()) {
        return Err(error(MediaErrorCode::InvalidInput, "输出句柄指针无效"));
    }
    *out = 0;
    Ok(())
}
unsafe fn register(
    token: u64,
    registration: *const native::PlatformRegistration,
    out: *mut u64,
    error_out: *mut native::Error,
    capture: bool,
) -> i32 {
    result(error_out, || {
        output(out)?;
        let registry = PlatformRegistry::lookup(token)?;
        header(registration)?;
        *out = registry.register(&*registration, capture)?;
        Ok(())
    })
}
unsafe fn acquire(
    token: u64,
    id: u64,
    out: *mut u64,
    binding: *mut native::PlatformBinding,
    error_out: *mut native::Error,
    capture: bool,
) -> i32 {
    result(error_out, || {
        output(out)?;
        header(binding)?;
        *binding = native::PlatformBinding {
            abi_version: native::ABI_VERSION,
            struct_size: size_of::<native::PlatformBinding>() as u32,
            kind: 0,
            reserved: 0,
            native_object: std::ptr::null_mut(),
            java_vm: std::ptr::null_mut(),
            java_global_ref: std::ptr::null_mut(),
        };
        let (pin, value) = PlatformRegistry::lookup(token)?.acquire(id, capture)?;
        *binding = value;
        *out = pin;
        Ok(())
    })
}
/// # Safety
/// 调用方按冻结C ABI提供有效、对齐且在调用期间存活的输入/输出缓冲。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_register_surface_v1(
    token: u64,
    registration: *const native::PlatformRegistration,
    out: *mut u64,
    error: *mut native::Error,
) -> i32 {
    register(token, registration, out, error, false)
}
/// # Safety
/// 输出错误结构遵循冻结C ABI；token和id必须来自本进程登记。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_unregister_surface_v1(
    token: u64,
    id: u64,
    error: *mut native::Error,
) -> i32 {
    result(error, || {
        PlatformRegistry::lookup(token)?.unregister(id, false)
    })
}
/// # Safety
/// 输出缓冲有效；返回binding只借用到对应pin释放。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_acquire_surface_v1(
    token: u64,
    id: u64,
    pin: *mut u64,
    binding: *mut native::PlatformBinding,
    error: *mut native::Error,
) -> i32 {
    acquire(token, id, pin, binding, error, false)
}
/// # Safety
/// 登记时JNIEnv来自当前线程，Java对象在调用期间有效。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_register_capture_v1(
    token: u64,
    registration: *const native::PlatformRegistration,
    out: *mut u64,
    error: *mut native::Error,
) -> i32 {
    register(token, registration, out, error, true)
}
/// # Safety
/// 输出错误结构遵循冻结C ABI；token和id必须来自本进程登记。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_unregister_capture_v1(
    token: u64,
    id: u64,
    error: *mut native::Error,
) -> i32 {
    result(error, || {
        PlatformRegistry::lookup(token)?.unregister(id, true)
    })
}
/// # Safety
/// 输出缓冲有效；返回JavaVM/GlobalRef只借用到对应pin释放。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_acquire_capture_v1(
    token: u64,
    id: u64,
    pin: *mut u64,
    binding: *mut native::PlatformBinding,
    error: *mut native::Error,
) -> i32 {
    acquire(token, id, pin, binding, error, true)
}
/// # Safety
/// 输出错误结构遵循冻结C ABI；消费者已停止使用该pin的所有对象。
#[no_mangle]
pub unsafe extern "C" fn oreach_media_release_platform_pin_v1(
    token: u64,
    pin: u64,
    error: *mut native::Error,
) -> i32 {
    result(error, || PlatformRegistry::lookup(token)?.release(pin))
}
