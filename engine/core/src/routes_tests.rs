// SPDX-License-Identifier: AGPL-3.0-only
use super::{remote_device, route_peer};
use crate::{
    control_plane::SessionGrant::{DiagnosticEcho, MediaSession},
    tailnet_media::DEFAULT_PORT,
};
use oreach_tunnel::Snapshot;
use serde_json::json;

fn snapshot() -> Snapshot {
    serde_json::from_value(json!({
        "logged_in": true, "display_name": "user", "login_url": "", "backend_state": "Running",
        "self": {"id": "local", "name": "same-mofo"}, "local_addresses": ["100.64.0.1"],
        "peers": [{
            "id": "remote", "name": "same-mofo", "addresses": ["100.64.0.2"], "online": true,
            "same_account": true, "path": "unknown", "measurement_state": "unmeasured"
        }]
    }))
    .unwrap()
}

#[test]
fn account_routes_reject_the_registered_device_id() {
    let local = "ab".repeat(32);
    assert_eq!(
        remote_device(&local, &local).unwrap_err().code,
        "self_target"
    );
    assert!(remote_device(&"ac".repeat(32), &local).is_ok());
}

#[test]
fn local_invitation_is_rejected_before_dialling_or_replacing_state() {
    let engine = crate::Engine::new(None).unwrap();
    let invite =
        ornova::Invitation::create(&engine.identity, "127.0.0.1:45678".parse().unwrap(), 60)
            .unwrap()
            .to_uri()
            .unwrap();
    for (op, input) in [
        ("connect", json!({"invite": invite})),
        (
            "routes",
            json!({"invite": invite, "target_device_id": engine.identity.device_id()}),
        ),
    ] {
        assert_eq!(
            engine.request(op, &input.to_string()).unwrap_err().code,
            "self_target"
        );
    }
    assert_eq!(engine.status()["status"], "idle");
    let key = engine.identity.public_key();
    let host = engine.create_media_invitation("127.0.0.1:0".parse().unwrap(), None, key, true);
    let client = engine.connect_media_invitation(
        &invite,
        key,
        true,
        Default::default(),
        std::time::Duration::ZERO,
    );
    for error in [host.err().unwrap(), client.err().unwrap()] {
        assert_eq!(error.code, oreach_media_api::MediaErrorCode::Unauthorized);
    }
}

#[test]
fn tailnet_routes_distinguish_names_from_identity_and_reject_local_addresses() {
    let mut state = snapshot();
    let target = route_peer(&state, "remote", MediaSession, DEFAULT_PORT).unwrap();
    assert_eq!(target.id, "remote");
    assert!(route_peer(&state, "same-mofo", MediaSession, DEFAULT_PORT).is_err());
    assert_eq!(
        route_peer(&state, "local", MediaSession, DEFAULT_PORT)
            .unwrap_err()
            .code,
        "self_target"
    );
    state.peers[0].addresses.push("::ffff:100.64.0.1".into());
    assert_eq!(
        route_peer(&state, "remote", MediaSession, DEFAULT_PORT)
            .unwrap_err()
            .code,
        "self_target"
    );
}

#[test]
fn tailnet_routes_require_a_unique_live_identity_at_each_lookup() {
    let mut state = snapshot();
    assert!(route_peer(&state, "remote", MediaSession, DEFAULT_PORT).is_ok());
    state.peers.push(state.peers[0].clone());
    assert_eq!(
        route_peer(&state, "remote", MediaSession, DEFAULT_PORT)
            .unwrap_err()
            .code,
        "identity_changed"
    );
    state.peers.pop();
    state.peers[0].online = false;
    assert!(route_peer(&state, "remote", MediaSession, DEFAULT_PORT).is_err());
    state.peers[0].online = true;
    state.self_node = None;
    assert!(route_peer(&state, "remote", MediaSession, DEFAULT_PORT).is_err());
}

#[test]
fn default_tailnet_host_requires_same_account_but_explicit_consent_and_diagnostics_remain() {
    let mut state = snapshot();
    state.peers[0].same_account = false;
    assert_eq!(
        route_peer(&state, "remote", MediaSession, DEFAULT_PORT)
            .unwrap_err()
            .code,
        "permission_denied"
    );
    assert!(route_peer(&state, "remote", DiagnosticEcho, DEFAULT_PORT).is_ok());
    assert!(route_peer(&state, "remote", MediaSession, 49152).is_ok());
}
