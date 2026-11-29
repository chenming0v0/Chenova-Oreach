// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::Engine;
use serde_json::{json, Value};
use std::{
    sync::Arc,
    thread,
    time::{Duration, Instant},
};
fn call(e: &Engine, op: &str, v: Value) -> Value {
    serde_json::from_str(&e.request(op, &v.to_string()).unwrap()).unwrap()
}
#[test]
fn invitation_route_selects_real_peer_and_rejects_wrong_target_without_fallback() {
    let host = Engine::new(None).unwrap();
    let client = Engine::new(None).unwrap();
    let h = call(&host, "info", json!({}));
    let invitation = call(&host, "listen", json!({"bind_addr":"127.0.0.1:0"}));
    let choices = call(
        &client,
        "routes",
        json!({"target_device_id":h["device_id"],"invite":invitation["invite"],"expected_peer_public_key":h["public_key"]}),
    );
    let id = &choices["routes"][0]["route_id"];
    assert_eq!(
        client
            .request(
                "connect",
                &json!({"route_id":id,"target_device_id":"00".repeat(32)}).to_string()
            )
            .unwrap_err()
            .code,
        "route_unavailable"
    );
    let result = call(
        &client,
        "connect",
        json!({"route_id":id,"target_device_id":h["device_id"]}),
    );
    assert_eq!(result["route_id"], *id);
    assert_eq!(
        call(&client, "probe", json!({"message":"route"}))["message"],
        "route"
    );
    client.shutdown();
    host.shutdown();
}
#[test]
fn routes_expire_and_never_fall_back_to_supplied_invitation() {
    let host = Engine::new(None).unwrap();
    let client = Engine::new(None).unwrap();
    let h = call(&host, "info", json!({}));
    let invitation = call(&host, "listen", json!({"bind_addr":"127.0.0.1:0"}));
    let choices = call(
        &client,
        "routes",
        json!({"target_device_id":h["device_id"],"invite":invitation["invite"]}),
    );
    let r = &choices["routes"][0];
    assert_eq!(client.request("connect",&json!({"route_id":r["route_id"],"target_device_id":h["device_id"],"invite":invitation["invite"]}).to_string()).unwrap_err().code,"invalid_input");
    thread::sleep(Duration::from_secs(31));
    assert_eq!(
        client
            .request(
                "connect",
                &json!({"route_id":r["route_id"],"target_device_id":h["device_id"]}).to_string()
            )
            .unwrap_err()
            .code,
        "route_expired"
    );
}
#[test]
fn untrusted_json_cannot_load_native_library_or_export_a_signer() {
    let e = Engine::new(None).unwrap();
    assert_eq!(e.request("tailscale",r#"{"op":"initialize","library_path":"C:/untrusted.dll","state_dir":"C:/state","hostname":"x"}"#).unwrap_err().code,"permission_denied");
    assert_eq!(
        e.request("sign", r#"{"message":"anything"}"#)
            .unwrap_err()
            .code,
        "unsupported"
    );
    assert_eq!(
        call(&e, "info", json!({}))["capabilities"]["tailscale_identity"],
        false
    );
}
#[test]
fn old_invitation_connect_and_bounded_cancel_still_work() {
    let host = Engine::new(None).unwrap();
    let client = Arc::new(Engine::new(None).unwrap());
    let invitation = call(&host, "listen", json!({"bind_addr":"127.0.0.1:0"}));
    let result = call(&client, "connect", json!({"invite":invitation["invite"]}));
    assert_eq!(result["status"], "connected");
    let start = Instant::now();
    call(&client, "disconnect", json!({}));
    assert!(start.elapsed() < Duration::from_secs(1));
}
