// SPDX-License-Identifier: AGPL-3.0-only
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_engine::{Engine, EngineError};
use serde_json::{json, Value};
use std::net::UdpSocket;
use std::sync::Arc;
use std::time::{Duration, Instant};

fn call(engine: &Engine, operation: &str, payload: Value) -> Value {
    serde_json::from_str(
        &engine
            .request(operation.into(), payload.to_string())
            .expect("引擎调用应成功"),
    )
    .unwrap()
}

fn code(error: EngineError) -> String {
    match error {
        EngineError::Failure { code, .. } => code,
    }
}

fn pair() -> (Arc<Engine>, Arc<Engine>, Value) {
    let host = Engine::new(None).unwrap();
    let client = Engine::new(None).unwrap();
    let offer = call(&host, "listen", json!({"bind_addr":"127.0.0.1:0"}));
    let session = call(&client, "connect", json!({"invite":offer["invite"]}));
    assert_eq!(session["status"], "connected");
    assert_eq!(
        session["peer_device_id"],
        call(&host, "info", json!({}))["device_id"]
    );
    let deadline = Instant::now() + Duration::from_secs(2);
    while call(&host, "status", json!({}))["status"] != "connected" && Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(10));
    }
    let host_state = call(&host, "status", json!({}));
    assert_eq!(host_state["session_id"], session["session_id"]);
    (host, client, offer)
}

#[test]
fn real_udp_roundtrip_both_directions_and_release() {
    let (host, client, offer) = pair();
    for (engine, message) in [
        (&client, "hello 辰转星".to_owned()),
        (&host, "x".repeat(495)),
    ] {
        let reply = call(engine, "probe", json!({"message":message}));
        assert_eq!(reply["message"], message);
        assert!(reply["rtt_ms"].as_f64().unwrap() >= 0.0);
    }
    assert_eq!(call(&client, "disconnect", json!({}))["status"], "idle");
    let limit = Instant::now() + Duration::from_secs(3);
    while call(&host, "status", json!({}))["status"] == "connected" && Instant::now() < limit {
        std::thread::sleep(Duration::from_millis(20));
    }
    assert_ne!(call(&host, "status", json!({}))["status"], "connected");
    host.shutdown();
    client.shutdown();
    let _released =
        UdpSocket::bind(offer["address"].as_str().unwrap()).expect("shutdown 应释放监听端口");
}

#[test]
fn identity_restore_capabilities_and_validation() {
    let engine = Engine::new(None).unwrap();
    let info = call(&engine, "info", json!({}));
    let exported = call(&engine, "export_identity", json!({}));
    let restored = Engine::new(Some(exported["pkcs8_pem"].as_str().unwrap().to_owned())).unwrap();
    // 避免 assert_eq! 在失败时输出身份材料。
    let second = call(&restored, "export_identity", json!({}));
    assert!(second["pkcs8_pem"] == exported["pkcs8_pem"]);
    assert_eq!(
        call(&restored, "info", json!({}))["device_id"],
        info["device_id"]
    );
    assert_eq!(info["capabilities"]["direct_udp"], true);
    for key in ["stun", "tailscale", "media_host", "media_client"] {
        assert_eq!(info["capabilities"][key], false);
    }
    assert!(Engine::new(Some("invalid key".into())).is_err());
    assert_eq!(
        code(
            engine
                .request(
                    "probe".into(),
                    json!({"message":"x".repeat(496)}).to_string()
                )
                .unwrap_err()
        ),
        "invalid_input"
    );
    assert_eq!(
        code(engine.request("tailscale".into(), "{}".into()).unwrap_err()),
        "invalid_input"
    );
    assert_eq!(
        code(
            engine
                .request("tailscale".into(), json!({"op":"snapshot"}).to_string())
                .unwrap_err()
        ),
        "unsupported"
    );
    assert_eq!(
        code(engine.request("info".into(), "[]".into()).unwrap_err()),
        "invalid_input"
    );
    engine.shutdown();
    engine.shutdown();
    assert_eq!(call(&engine, "status", json!({}))["status"], "closed");
    assert_eq!(
        code(engine.request("listen".into(), "{}".into()).unwrap_err()),
        "unavailable"
    );
}

#[test]
fn ffi_failure_preserves_code_and_detail() {
    let engine = Engine::new(None).unwrap();
    let error = engine.request("unknown".into(), "{}".into()).unwrap_err();
    let display = error.to_string();
    let EngineError::Failure { code, detail } = error;
    assert_eq!(code, "unsupported");
    assert!(!detail.is_empty() && detail.len() <= 512);
    assert_eq!(display, format!("{code}: {detail}"));
    engine.shutdown();
}

#[test]
fn expired_and_consumed_invites_do_not_connect() {
    let (host, client, offer) = pair();
    let invite = offer["invite"].as_str().unwrap();
    let encoded = invite.split('#').nth(1).unwrap();
    let mut document: Value =
        serde_json::from_slice(&URL_SAFE_NO_PAD.decode(encoded).unwrap()).unwrap();
    document["expires_at"] = json!(1);
    let expired = format!(
        "ornova://invite/v1#{}",
        URL_SAFE_NO_PAD.encode(document.to_string())
    );
    let other = Engine::new(None).unwrap();
    assert_eq!(
        code(
            other
                .request("connect".into(), json!({"invite":expired}).to_string())
                .unwrap_err()
        ),
        "invitation_expired"
    );
    let replay = other.request("connect".into(), json!({"invite":invite}).to_string());
    assert!(replay.is_err(), "已消费邀请不能建立第二个会话");
    assert_eq!(
        call(&client, "probe", json!({"message":"still alive"}))["message"],
        "still alive"
    );
    host.shutdown();
    client.shutdown();
    other.shutdown();
}

#[test]
fn stop_waiting_listener_and_reopen_same_address() {
    let engine = Engine::new(None).unwrap();
    let offer = call(&engine, "listen", json!({"bind_addr":"127.0.0.1:0"}));
    // 让后台监听进入 accept，避免只覆盖尚未启动的线程。
    std::thread::sleep(Duration::from_millis(100));
    let started = Instant::now();
    assert_eq!(call(&engine, "disconnect", json!({}))["status"], "idle");
    assert!(started.elapsed() < Duration::from_secs(2));
    let reopened = call(&engine, "listen", json!({"bind_addr":offer["address"]}));
    assert!(reopened["invite"] != offer["invite"]);
    engine.shutdown();
    let _socket = UdpSocket::bind(offer["address"].as_str().unwrap()).unwrap();
}

#[test]
fn disconnect_during_connect_cannot_publish_connected_later() {
    let host = Engine::new(None).unwrap();
    let offer = call(&host, "listen", json!({"bind_addr":"127.0.0.1:0"}));
    host.shutdown();
    let engine = Engine::new(None).unwrap();
    let in_flight = engine.clone();
    let invite = offer["invite"].clone();
    let join = std::thread::spawn(move || {
        in_flight.request("connect".into(), json!({"invite":invite}).to_string())
    });
    let deadline = Instant::now() + Duration::from_secs(2);
    while call(&engine, "status", json!({}))["status"] != "connecting" && Instant::now() < deadline
    {
        std::thread::sleep(Duration::from_millis(10));
    }
    let started = Instant::now();
    call(&engine, "disconnect", json!({}));
    assert!(join.join().unwrap().is_err());
    assert!(started.elapsed() < Duration::from_secs(1));
    assert_eq!(call(&engine, "status", json!({}))["status"], "idle");
    engine.shutdown();
}

#[test]
fn pins_and_authenticated_public_key_metadata() {
    let host = Engine::new(None).unwrap();
    let client = Engine::new(None).unwrap();
    let host_key = call(&host, "info", json!({}))["public_key"].clone();
    let client_key = call(&client, "info", json!({}))["public_key"].clone();
    let metadata = call(&host, "transport_identity", json!({}));
    assert_eq!(metadata["profile"], "quic-v1-x509/1");
    let offer = call(
        &host,
        "listen",
        json!({"bind_addr":"127.0.0.1:0", "expected_peer_public_key":client_key}),
    );
    assert_eq!(code(client.request("connect".into(), json!({"invite":offer["invite"], "expected_peer_public_key":URL_SAFE_NO_PAD.encode([9; 32])}).to_string()).unwrap_err()), "identity_changed");
    let connection = call(
        &client,
        "connect",
        json!({"invite":offer["invite"], "expected_peer_public_key":host_key}),
    );
    assert_eq!(connection["peer_public_key"], host_key);
    assert_eq!(connection["transport"], "quic-v1");
    assert_eq!(connection["protocol"], "ornova/0.2");
    assert_eq!(
        call(&client, "probe", json!({"message":"pinned"}))["message"],
        "pinned"
    );
    client.shutdown();
    host.shutdown();
}
