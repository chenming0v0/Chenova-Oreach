// SPDX-License-Identifier: AGPL-3.0-only
use oreach_engine::platform::*;
use oreach_media_api::native as n;
use std::{mem::size_of, ptr::null_mut};
fn cloud() {
    assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
}
fn binding() -> n::PlatformBinding {
    n::PlatformBinding {
        abi_version: 1,
        struct_size: size_of::<n::PlatformBinding>() as u32,
        kind: 0,
        reserved: 0,
        native_object: null_mut(),
        java_vm: null_mut(),
        java_global_ref: null_mut(),
    }
}
#[test]
fn stale_token_and_failure_outputs() {
    cloud();
    let registry = PlatformRegistry::new().unwrap();
    let token = registry.token();
    let mut pin = 99;
    let mut b = binding();
    unsafe {
        assert_eq!(
            oreach_media_acquire_surface_v1(token, u64::MAX, &mut pin, &mut b, null_mut()),
            n::STALE_HANDLE
        );
    }
    assert_eq!(pin, 0);
    assert!(b.native_object.is_null());
    registry.begin_close();
    registry.finish_close().unwrap();
    unsafe {
        assert_eq!(
            oreach_media_acquire_surface_v1(token, 1, &mut pin, &mut b, null_mut()),
            n::UNAUTHORIZED
        );
    }
}
#[cfg(windows)]
#[test]
fn real_hwnd_is_pinned_until_unregister_retry() {
    use std::ffi::c_void;
    #[link(name = "user32")]
    extern "system" {
        fn CreateWindowExW(
            ex: u32,
            class: *const u16,
            name: *const u16,
            style: u32,
            x: i32,
            y: i32,
            w: i32,
            h: i32,
            parent: *mut c_void,
            menu: *mut c_void,
            instance: *mut c_void,
            param: *mut c_void,
        ) -> *mut c_void;
        fn DestroyWindow(hwnd: *mut c_void) -> i32;
    }
    cloud();
    let class: Vec<u16> = "STATIC\0".encode_utf16().collect();
    let name: Vec<u16> = "registry58\0".encode_utf16().collect();
    let hwnd = unsafe {
        CreateWindowExW(
            0,
            class.as_ptr(),
            name.as_ptr(),
            0,
            0,
            0,
            64,
            64,
            null_mut(),
            null_mut(),
            null_mut(),
            null_mut(),
        )
    };
    assert!(!hwnd.is_null());
    let registry = PlatformRegistry::new().unwrap();
    let other = PlatformRegistry::new().unwrap();
    let token = registry.token();
    let registration = n::PlatformRegistration {
        abi_version: 1,
        struct_size: size_of::<n::PlatformRegistration>() as u32,
        kind: n::PLATFORM_WINDOWS_HWND,
        reserved: 0,
        native_object: hwnd,
        jni_env: null_mut(),
        java_object: null_mut(),
    };
    let mut id = 0;
    let mut pin = 0;
    let mut b = binding();
    unsafe {
        assert_eq!(
            oreach_media_register_surface_v1(token, &registration, &mut id, null_mut()),
            n::OK
        );
        assert_eq!(
            oreach_media_acquire_surface_v1(other.token(), id, &mut pin, &mut b, null_mut()),
            n::STALE_HANDLE
        );
        assert_eq!(
            oreach_media_acquire_surface_v1(token, id, &mut pin, &mut b, null_mut()),
            n::OK
        );
        assert_eq!(b.native_object, hwnd);
        assert_eq!(
            oreach_media_unregister_surface_v1(token, id, null_mut()),
            n::BUSY
        );
        let mut late = 7;
        assert_eq!(
            oreach_media_acquire_surface_v1(token, id, &mut late, &mut b, null_mut()),
            n::STALE_HANDLE
        );
        assert_eq!(late, 0);
        assert_eq!(
            oreach_media_release_platform_pin_v1(other.token(), pin, null_mut()),
            n::STALE_HANDLE
        );
        assert_eq!(
            oreach_media_release_platform_pin_v1(token, pin, null_mut()),
            n::OK
        );
        assert_eq!(
            oreach_media_release_platform_pin_v1(token, pin, null_mut()),
            n::STALE_HANDLE
        );
        assert_eq!(
            oreach_media_unregister_surface_v1(token, id, null_mut()),
            n::OK
        );
        assert_eq!(
            oreach_media_unregister_surface_v1(token, id, null_mut()),
            n::STALE_HANDLE
        );
        assert_ne!(DestroyWindow(hwnd), 0);
    }
    registry.finish_close().unwrap();
    other.finish_close().unwrap();
}
#[test]
fn media_error_json_survives_ffi_and_no_default_backend() {
    cloud();
    let engine = oreach_engine::Engine::new(None).unwrap();
    let caps: serde_json::Value = serde_json::from_str(
        &engine
            .request("media.capabilities".into(), "{\"schema_version\":1}".into())
            .unwrap(),
    )
    .unwrap();
    assert_eq!(caps["client"]["compiled"], false);
    assert_eq!(caps["host"]["available"], false);
    let error = oreach_media_api::MediaError {
        code: oreach_media_api::MediaErrorCode::Busy,
        stage: oreach_media_api::MediaStage::Stop,
        detail: "资源回收".repeat(100),
        retryable: true,
        upstream_code: Some(-31),
    };
    let converted: oreach_engine::EngineError = error.into();
    let oreach_engine::EngineError::Failure { detail, .. } = converted;
    let parsed: oreach_media_api::RequestFailure = serde_json::from_str(&detail).unwrap();
    assert_eq!(parsed.error.upstream_code, Some(-31));
    assert!(detail.len() > 512);
    engine.shutdown_media().unwrap();
}

#[test]
fn trusted_assembly_exposes_shared_manager_without_fabricated_media_connection() {
    cloud();
    let engine = oreach_engine::Engine::new(None).unwrap();
    let manager = engine.media_manager();
    assert!(!manager.capabilities().client.compiled);
    assert!(engine.take_media_transport("unapproved").is_err());
    assert!(engine.authenticated_session().is_err());
    assert!(engine.tailscale_peer("uninitialized").is_err());
    engine.shutdown_media().unwrap();
    assert!(manager.request("media.host.prepare", "{}").is_err());
}
