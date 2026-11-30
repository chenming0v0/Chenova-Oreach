// SPDX-License-Identifier: AGPL-3.0-only
#[allow(dead_code)]
#[path = "../../../engine/media-client/src/ffi.rs"]
mod ffi;
use oreach_media_api::*;
use std::{
    num::NonZeroU64,
    sync::{
        atomic::{AtomicBool, AtomicU64},
        Arc,
    },
};
use zeroize::Zeroizing;
struct Events;
impl BackendEvents for Events {
    fn emit(&self, _: &MediaContext, _: BackendEvent) {}
}
struct Store;
impl PairingSecretStore for Store {
    fn read(&self, _: &str) -> MediaResult<Option<Zeroizing<Vec<u8>>>> {
        Ok(None)
    }
    fn write(&self, _: &str, _: &[u8]) -> MediaResult<()> {
        Err(ffi::failure(
            MediaErrorCode::Io,
            MediaStage::Pairing,
            "ABI测试禁止身份写入",
        ))
    }
    fn remove(&self, _: &str) -> MediaResult<()> {
        Ok(())
    }
}
#[test]
fn load_ucrt64_library_from_rust_and_call_frozen_abi() {
    let path = std::env::var_os("OREACH_PROTOCOL_LIBRARY")
        .expect("云端必须设置OREACH_PROTOCOL_LIBRARY绝对路径");
    let library = unsafe { ffi::NativeLibrary::load(std::path::Path::new(&path)) }.unwrap();
    let context = MediaContext {
        media_id: MediaSessionId(NonZeroU64::new(1).unwrap()),
        wire_media_id: WireMediaId(NonZeroU64::new(2).unwrap()),
        session_id: "abi-test".into(),
        generation: Generation(NonZeroU64::new(3).unwrap()),
    };
    let callbacks = Arc::new(ffi::Callbacks {
        context,
        events: Arc::new(Events),
        store: Arc::new(Store),
        library: library.clone(),
        handle: AtomicU64::new(0),
        terminal: AtomicBool::new(false),
    });
    let mut client = library.create(callbacks).unwrap();
    let error = ffi::checked(|e| unsafe { (library.start)(client.handle, e) }).unwrap_err();
    assert_eq!(error.code, MediaErrorCode::InvalidState);
    ffi::checked(|e| unsafe { (library.interrupt)(client.handle, e) }).unwrap();
    ffi::checked(|e| unsafe { (library.stop)(client.handle, e) }).unwrap();
    client.destroy().unwrap();
    let stale = ffi::checked(|e| unsafe { (library.interrupt)(client.handle, e) }).unwrap_err();
    assert_eq!(stale.code, MediaErrorCode::StaleHandle);
}
