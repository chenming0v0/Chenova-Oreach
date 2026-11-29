// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::{native as n, RoleCapabilities};
use oreach_windows_media::WindowsMediaLibrary;
use std::{mem::size_of, path::PathBuf};

#[test]
fn msvc_loads_ucrt64_windows_sinks() {
    assert_eq!(
        std::env::var("GITHUB_ACTIONS").as_deref(),
        Ok("true"),
        "仅在 GitHub 云端运行"
    );
    assert_ne!(
        std::env::var("COMPUTERNAME")
            .unwrap_or_default()
            .to_lowercase(),
        "hei1491"
    );
    let path = PathBuf::from(
        std::env::var_os("OREACH_WINDOWS_MEDIA_LIBRARY").expect("需要原生 DLL 绝对路径"),
    );
    let lib = unsafe { WindowsMediaLibrary::load(&path) }.expect("真实 Windows DLL 加载");
    let capabilities: RoleCapabilities = lib.capabilities().expect("能力 JSON 跨 ABI 往返");
    assert!(capabilities.compiled);
    assert_eq!(capabilities.max_sessions, 1);
    assert_eq!(size_of::<n::VideoSink>(), 64);
    assert_eq!(size_of::<n::AudioSink>(), 64);
    let raw = unsafe { libloading::Library::new(path) }.unwrap();
    type Destroy = unsafe extern "C" fn(u64, *mut n::Error) -> i32;
    let destroy =
        unsafe { raw.get::<Destroy>(b"oreach_media_windows_sinks_destroy_v1\0") }.unwrap();
    let mut detail = [0u8; 1];
    let mut error = n::Error {
        abi_version: 1,
        struct_size: size_of::<n::Error>() as u32,
        code: 0,
        stage: 0,
        upstream_code: 0,
        has_upstream_code: 0,
        detail: n::Buffer {
            abi_version: 1,
            struct_size: size_of::<n::Buffer>() as u32,
            data: detail.as_mut_ptr(),
            capacity: 1,
            written: 0,
        },
    };
    assert_eq!(unsafe { destroy(u64::MAX, &mut error) }, n::STALE_HANDLE);
    assert_eq!(error.code, n::STALE_HANDLE);
    assert!(error.detail.written > 1);
    assert_eq!(detail, [0]);
}
