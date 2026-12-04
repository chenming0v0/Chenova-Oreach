// SPDX-License-Identifier: AGPL-3.0-only
use super::*;

fn expected() -> MediaRouteBinding {
    MediaRouteBinding {
        profile_id: String::new(),
        route_id: "tailnet-route".into(),
        session_id: "session".into(),
        peer_device_id: "stable-peer".into(),
        peer_public_key: String::new(),
        role: PlatformMediaRole::Client,
        generation: u64::MAX,
        grant: "media_session".into(),
    }
}
fn snapshot() -> Value {
    json!({"route_id":"tailnet-route", "session_id":"session", "peer_id":"stable-peer",
        "peer_device_id":"stable-peer", "role":"client", "source":"tailscale",
        "protocol":"oreach-tailnet-media/1", "transport":"tailscale", "grant":"media_session",
        "status":"media_authorized", "state":"active", "generation":u64::MAX,
        "current_node":"runtime-epoch", "local_generation":0, "local_ip":"100.64.0.1",
        "peer_ip":"100.64.0.2", "media_ready":false})
}
#[test]
fn tailnet_business_context_rejects_each_changed_or_missing_field() {
    let expected = expected();
    assert!(matches(&expected, &snapshot()).is_ok());
    for key in [
        "route_id",
        "session_id",
        "peer_id",
        "peer_device_id",
        "role",
        "source",
        "protocol",
        "transport",
        "grant",
        "status",
        "state",
        "generation",
        "media_ready",
    ] {
        let mut changed = snapshot();
        changed[key] = json!("other");
        assert!(matches(&expected, &changed).is_err(), "{key}");
        let mut missing = snapshot();
        missing.as_object_mut().unwrap().remove(key);
        assert!(matches(&expected, &missing).is_err(), "{key}");
    }
}
#[test]
fn tailnet_cannot_use_quic_identity_or_transport_socket_grant() {
    let mut binding = expected();
    binding.profile_id = "ornova-profile".into();
    assert!(matches(&binding, &snapshot()).is_err());
    binding.profile_id.clear();
    binding.peer_public_key = "invented-key".into();
    assert!(matches(&binding, &snapshot()).is_err());
    binding.peer_public_key.clear();
    binding.grant = "transport_socket".into();
    assert!(matches(&binding, &snapshot()).is_err());
    binding.grant = "media_session".into();
    binding.generation = 0;
    assert!(matches(&binding, &snapshot()).is_err());
    binding.generation = u64::MAX;
    let mut host = snapshot();
    host["role"] = json!("host");
    assert!(matches(&binding, &host).is_err());
    binding.role = PlatformMediaRole::Host;
    assert!(matches(&binding, &host).is_ok());
}
#[test]
fn tailnet_namespace_isolates_peer_runtime_and_login_generation() {
    let initial = identity(&snapshot()).unwrap();
    let key = namespace(&initial);
    assert!(key.starts_with("tailnet/"));
    for (field, value) in [
        ("current_node", json!("next-runtime")),
        ("peer_id", json!("other-peer")),
        ("local_generation", json!(1)),
    ] {
        let mut other = snapshot();
        other[field] = value;
        assert_ne!(key, namespace(&identity(&other).unwrap()), "{field}");
    }
    for field in [
        "current_node",
        "local_generation",
        "local_ip",
        "peer_ip",
        "peer_id",
    ] {
        let mut missing = snapshot();
        missing.as_object_mut().unwrap().remove(field);
        assert!(identity(&missing).is_err(), "{field}");
    }
    let mut wrong = snapshot();
    wrong["local_generation"] = json!("0");
    assert!(identity(&wrong).is_err());
}
#[test]
fn ordinary_json_and_empty_profile_cannot_create_tailnet_owner() {
    let engine = Engine::new(None).unwrap();
    assert!(TailnetApproval::read(&engine, &expected())
        .unwrap()
        .is_none());
    assert!(engine.take_tailnet_media("tailnet-route").is_err());
    for operation in [
        "media.tailnet.takeover",
        "media.route.takeover",
        "tailnet_media",
    ] {
        assert!(engine
            .request(operation.into(), snapshot().to_string())
            .is_err());
    }
    engine.shutdown_media().unwrap();
}

#[path = "tailnet_cloud_tests.rs"]
mod cloud;
