// SPDX-License-Identifier: AGPL-3.0-only
use oreach_engine::{Engine, EngineError};
#[test]
fn ffi_forwards_control_capabilities_and_preserves_stable_failures() {
    let e = Engine::new(None).unwrap();
    let info = e.request("info".into(), "{}".into()).unwrap();
    assert!(info.contains("\"control_plane\":true"));
    assert!(info.contains("\"route_selection\":true"));
    match e
        .request(
            "control_plane".into(),
            r#"{"op":"status","profile_id":"missing"}"#.into(),
        )
        .unwrap_err()
    {
        EngineError::Failure { code, detail } => {
            assert_eq!(code, "unauthorized");
            assert!(!detail.is_empty());
        }
    }
    match e
        .request(
            "tailscale".into(),
            r#"{"op":"initialize","library_path":"C:/remote.dll"}"#.into(),
        )
        .unwrap_err()
    {
        EngineError::Failure { code, .. } => assert_eq!(code, "permission_denied"),
    }
    e.shutdown();
}
