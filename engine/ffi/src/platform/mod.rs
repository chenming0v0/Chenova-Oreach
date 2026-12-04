// SPDX-License-Identifier: AGPL-3.0-only
mod abi;
#[cfg(target_os = "android")]
mod android;
mod registry;
#[cfg(windows)]
mod windows;
pub use abi::*;
use oreach_media_api::{native, MediaError, MediaErrorCode, MediaStage};
pub use registry::PlatformRegistry;
use std::ffi::c_void;
fn error(code: MediaErrorCode, detail: &str) -> MediaError {
    MediaError {
        code,
        stage: MediaStage::Registry,
        detail: detail.into(),
        retryable: code == MediaErrorCode::Busy,
        upstream_code: None,
    }
}
struct Object {
    kind: u32,
    native: usize,
    vm: usize,
    global: usize,
    released: std::sync::Mutex<bool>,
}
// 引用由registry持有；JNIEnv不保存，Java调用必须通过JavaVM attach。
unsafe impl Send for Object {}
unsafe impl Sync for Object {}
impl Object {
    unsafe fn register(
        r: &native::PlatformRegistration,
        capture: bool,
    ) -> Result<Self, MediaError> {
        if r.abi_version != native::ABI_VERSION
            || r.struct_size as usize != std::mem::size_of::<native::PlatformRegistration>()
            || r.reserved != 0
        {
            return Err(error(
                MediaErrorCode::InvalidInput,
                "平台注册ABI版本或布局无效",
            ));
        }
        if capture != (r.kind == native::PLATFORM_ANDROID_CAPTURE) {
            return Err(error(MediaErrorCode::InvalidInput, "平台注册类型不匹配"));
        }
        #[cfg(windows)]
        {
            windows::register(r)
        }
        #[cfg(target_os = "android")]
        {
            android::register(r)
        }
        #[cfg(not(any(windows, target_os = "android")))]
        {
            let _ = r;
            Err(error(
                MediaErrorCode::Unsupported,
                "当前平台没有原生媒体对象注册实现",
            ))
        }
    }
    fn binding(&self) -> native::PlatformBinding {
        native::PlatformBinding {
            abi_version: native::ABI_VERSION,
            struct_size: std::mem::size_of::<native::PlatformBinding>() as u32,
            kind: self.kind,
            reserved: 0,
            native_object: self.native as *mut c_void,
            java_vm: self.vm as *mut c_void,
            java_global_ref: self.global as *mut c_void,
        }
    }
    fn release(&self) -> Result<(), MediaError> {
        let mut released = self.released.lock().unwrap();
        if *released {
            return Ok(());
        }
        #[cfg(target_os = "android")]
        unsafe {
            android::release(self)?;
        }
        *released = true;
        Ok(())
    }
    fn valid(&self) -> bool {
        #[cfg(windows)]
        {
            windows::valid(self.native)
        }
        #[cfg(not(windows))]
        {
            true
        }
    }
}
impl Drop for Object {
    fn drop(&mut self) {
        let _ = self.release();
    }
}
