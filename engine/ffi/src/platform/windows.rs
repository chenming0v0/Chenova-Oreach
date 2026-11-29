// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
#[link(name = "user32")]
extern "system" {
    fn IsWindow(hwnd: *mut c_void) -> i32;
    fn GetWindowThreadProcessId(hwnd: *mut c_void, pid: *mut u32) -> u32;
}
#[link(name = "kernel32")]
extern "system" {
    fn GetCurrentProcessId() -> u32;
}
pub(super) fn valid(hwnd: usize) -> bool {
    unsafe {
        let mut pid = 0;
        IsWindow(hwnd as *mut c_void) != 0
            && GetWindowThreadProcessId(hwnd as *mut c_void, &mut pid) != 0
            && pid == GetCurrentProcessId()
    }
}
pub(super) unsafe fn register(r: &native::PlatformRegistration) -> Result<Object, MediaError> {
    if r.kind != native::PLATFORM_WINDOWS_HWND
        || r.native_object.is_null()
        || !r.jni_env.is_null()
        || !r.java_object.is_null()
    {
        return Err(error(
            MediaErrorCode::InvalidInput,
            "Windows登记只接受本进程HWND",
        ));
    }
    if !valid(r.native_object as usize) {
        return Err(error(
            MediaErrorCode::PermissionDenied,
            "HWND不属于当前进程或已失效",
        ));
    }
    Ok(Object {
        kind: r.kind,
        native: r.native_object as usize,
        vm: 0,
        global: 0,
        released: std::sync::Mutex::new(false),
    })
}
