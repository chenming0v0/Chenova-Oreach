// SPDX-License-Identifier: AGPL-3.0-only
use super::credentials;
use serde_json::{json, Value};
fn session() -> Value {
    json!({"session_id":"87".repeat(16),"state":"accepted","requested_grant":"media_session","expires_at":1120,"media_lease":{},"initiator":{"device_id":"11".repeat(32)},"target":{"device_id":"22".repeat(32)}})
}
fn credential() -> Value {
    json!({"session_id":"87".repeat(16),"device_id":"11".repeat(32),"requested_grant":"media_session","session_expires_at":1120,"credential_expires_at":1060,"username":"88".repeat(16),"password":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","realm":"onexus","refresh_after_seconds":30,"allocation_lifetime_seconds":600})
}
#[test]
fn credentials_bind_approved_session_device_grant_and_deadline() {
    let s = session();
    let c = credential();
    let device = "11".repeat(32);
    credentials::validate(&c, &s, &device, 1000).unwrap();
    for (field, value) in [
        ("state", json!("pending")),
        ("state", json!("closed")),
        ("requested_grant", json!("diagnostic_echo")),
        ("media_lease", Value::Null),
        ("session_id", json!("89".repeat(16))),
    ] {
        let mut wrong = s.clone();
        wrong[field] = value;
        assert!(credentials::validate(&c, &wrong, &device, 1000).is_err());
    }
    for (field, value) in [
        ("device_id", json!("22".repeat(32))),
        ("session_expires_at", json!(1121)),
        ("credential_expires_at", json!(1000)),
        ("credential_expires_at", json!(1061)),
        ("requested_grant", json!("diagnostic_echo")),
    ] {
        let mut wrong = c.clone();
        wrong[field] = value;
        assert!(credentials::validate(&wrong, &s, &device, 1000).is_err());
    }
}
#[test]
fn old_1400_policy_cannot_silently_reduce_media() {
    let mut value = json!({"enabled":true,"protocol":"turn","transport":"udp","realm":"onexus","peer_policy":"public_ipv4_only","allocation_lifetime_seconds":600,"urls":["turn:11.87.0.1:3478?transport=udp"]});
    assert_eq!(
        credentials::configuration_server(&value).unwrap_err().code,
        "mtu_unsupported"
    );
    value["max_peer_udp_payload"] = 1400.into();
    value["dont_fragment"] = true.into();
    assert_eq!(
        credentials::configuration_server(&value).unwrap_err().code,
        "mtu_unsupported"
    );
    value["max_peer_udp_payload"] = 1452.into();
    value["dont_fragment"] = false.into();
    assert_eq!(
        credentials::configuration_server(&value).unwrap_err().code,
        "mtu_unsupported"
    );
    value["dont_fragment"] = true.into();
    assert_eq!(
        credentials::configuration_server(&value).unwrap().port(),
        3478
    );
    value["urls"] = json!(["turn:user:password@11.87.0.1:3478?transport=udp"]);
    assert!(credentials::configuration_server(&value).is_err());
}
#[test]
fn turn_gate_allows_official_and_self_hosted_with_relay_capability() {
    let enabled = json!({"features":{"relay":true}});
    let disabled = json!({"features":{"relay":false}});
    let missing = json!({});
    assert!(credentials::source_supports_turn("self_hosted", &enabled));
    assert!(credentials::source_supports_turn("official", &enabled));
    assert!(!credentials::source_supports_turn("official", &disabled));
    assert!(!credentials::source_supports_turn("official", &missing));
    assert!(!credentials::source_supports_turn("self_hosted", &disabled));
    assert!(!credentials::source_supports_turn("tailscale", &enabled));
}
