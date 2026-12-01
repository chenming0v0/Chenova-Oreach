// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::{Engine, Error};
use serde_json::{json, Value};
use std::{
    sync::Arc,
    thread,
    time::{Duration, Instant},
};
fn call(e: &Engine, op: &str, v: Value) -> Result<Value, Error> {
    e.request(op, &v.to_string())
        .map(|s| serde_json::from_str(&s).unwrap())
}
fn cp(e: &Engine, v: Value) -> Value {
    call(e, "control_plane", v).unwrap()
}
fn source(id: &str, suffix: &str) -> Value {
    json!({"profile_id":id,"url":std::env::var(format!("OREACH_TEST_URL{suffix}")).unwrap(),"fingerprint":std::env::var(format!("OREACH_TEST_PIN{suffix}")).unwrap()})
}
fn account(e: &Engine, s: &Value, user: &str) {
    let mut v = s.clone();
    v.as_object_mut().unwrap().remove("profile_id");
    v["method"] = json!("POST");
    v["path"] = json!("/v0/auth/register");
    v["body"] = json!({"username":user,"password":"ci-only-password-49-strong"});
    call(e, "backend", v).unwrap();
}
fn register(e: &Engine, s: Value, user: &str) -> Value {
    let value = cp(
        e,
        json!({"op":"register","source":s,"username":user,"password":"ci-only-password-49-strong","display_name":"Cloud engine","platform":"windows"}),
    );
    assert!(value.get("device_token").is_none());
    assert!(value.get("access_token").is_none());
    assert!(value.get("pkcs8_pem").is_none());
    value
}
fn wait_session(e: &Engine, profile: &str, state: &str) -> Value {
    let end = Instant::now() + Duration::from_secs(25);
    loop {
        let v = cp(e, json!({"op":"sessions","profile_id":profile}));
        if let Some(v) = v["items"]
            .as_array()
            .unwrap()
            .iter()
            .find(|v| v["state"] == state)
        {
            return v.clone();
        }
        assert!(Instant::now() < end, "等待真实信令超时");
        thread::sleep(Duration::from_millis(100));
    }
}
fn route(e: &Engine, s: Value, target: &str) -> String {
    let value = call(
        e,
        "routes",
        json!({"target_device_id":target,"sources":[s]}),
    )
    .unwrap();
    let r = &value["routes"][0];
    assert_eq!(r["available"], true, "{value}");
    assert_eq!(r["path"], "direct-quic");
    assert_eq!(r["latency"]["target"], "server");
    r["route_id"].as_str().unwrap().into()
}
fn connect(e: Arc<Engine>, id: String, target: String) -> thread::JoinHandle<Result<Value, Error>> {
    thread::spawn(move || {
        call(
            &e,
            "connect",
            json!({"route_id":id,"target_device_id":target,"bind_addr":"127.0.0.1:0"}),
        )
    })
}
fn accept(host: &Engine, p: &Value, key: &str) {
    let v = cp(
        host,
        json!({"op":"accept","profile_id":"a","session_id":p["session_id"],"expected_revision":p["revision"],"expected_peer_public_key":key,"user_confirmed":true,"idempotency_key":"b1".repeat(16),"bind_addr":"127.0.0.1:0"}),
    );
    assert_eq!(v["state"], "accepted");
    assert!(v.get("admission").is_none());
}
fn wait_connected(e: &Engine, id: &str) {
    // 批准仅启动主机worker；客户端返回不代表主机已发布本端认证状态。
    let end = Instant::now() + Duration::from_secs(8);
    loop {
        let state = call(e, "status", json!({})).unwrap();
        if state["status"] == "connected" {
            assert_eq!(state["session_id"], id, "主机连接必须属于本次批准");
            return;
        }
        assert_eq!(state["status"], "connecting", "主机连接提前终止");
        assert!(Instant::now() < end, "等待主机发布已认证会话超时");
        thread::sleep(Duration::from_millis(50));
    }
}
#[test]
#[ignore = "由control_plane_e2e.py在GitHub临时真实HTTPS后端上执行"]
fn real_https_two_engines_register_approve_mtls_probe_revoke_and_isolate() {
    assert_eq!(std::env::var("CI").as_deref(), Ok("true"));
    let host = Arc::new(Engine::new(None).unwrap());
    let client = Arc::new(Engine::new(None).unwrap());
    let a = source("a", "");
    let b = source("b", "_B");
    account(&host, &a, "pair49");
    account(&host, &b, "other49");
    let h = register(&host, a.clone(), "pair49");
    let c = register(&client, a.clone(), "pair49");
    register(&client, b.clone(), "other49");
    let target = h["device"]["device_id"].as_str().unwrap().to_owned();
    let client_key = c["device"]["identity_key"]["public_key"].as_str().unwrap();
    let initial_lease = cp(
        &host,
        json!({"op":"listen","profile_id":"a","listen_window_seconds":120}),
    );
    let list = cp(&client, json!({"op":"list","profile_id":"a"}));
    assert_eq!(list["items"].as_array().unwrap().len(), 2);
    let second = cp(&client, json!({"op":"list","profile_id":"b"}));
    assert_eq!(second["items"].as_array().unwrap().len(), 1);
    // 先验收拒绝：pending不等于已建立连接，也不能绕过本地确认。
    let denied = connect(
        client.clone(),
        route(&client, a.clone(), &target),
        target.clone(),
    );
    let pending = wait_session(&host, "a", "pending");
    let error=call(&host,"control_plane",json!({"op":"accept","profile_id":"a","session_id":pending["session_id"],"expected_revision":pending["revision"],"expected_peer_public_key":client_key,"user_confirmed":false,"idempotency_key":"a2".repeat(16)})).unwrap_err();
    assert_eq!(error.code, "permission_denied");
    cp(
        &host,
        json!({"op":"reject","profile_id":"a","session_id":pending["session_id"],"expected_revision":pending["revision"],"idempotency_key":"a3".repeat(16)}),
    );
    assert_eq!(
        denied.join().unwrap().unwrap_err().code,
        "authorization_denied"
    );
    let cancelled = connect(
        client.clone(),
        route(&client, a.clone(), &target),
        target.clone(),
    );
    let pending_cancel = wait_session(&host, "a", "pending");
    let start = Instant::now();
    call(&client, "disconnect", json!({})).unwrap();
    assert!(start.elapsed() < Duration::from_secs(1));
    assert_eq!(cancelled.join().unwrap().unwrap_err().code, "cancelled");
    let end = Instant::now() + Duration::from_secs(12);
    loop {
        let values = cp(&host, json!({"op":"sessions","profile_id":"a"}));
        if values["items"]
            .as_array()
            .unwrap()
            .iter()
            .any(|v| v["session_id"] == pending_cancel["session_id"] && v["state"] != "pending")
        {
            break;
        }
        assert!(Instant::now() < end);
        thread::sleep(Duration::from_millis(100));
    }
    // 两引擎真实交换公开证书、mTLS认证、双向诊断；从公开状态读取待批准会话。
    let selected = route(&client, a.clone(), &target);
    let connection = connect(client.clone(), selected.clone(), target.clone());
    let pending = wait_session(&host, "a", "pending");
    accept(&host, &pending, client_key);
    // 重试相同批准不应重建listener或消费第二次context。
    accept(&host, &pending, client_key);
    let connected = connection.join().unwrap().unwrap();
    assert_eq!(connected["status"], "connected");
    assert_eq!(connected["route_id"], selected);
    assert_eq!(connected["peer_device_id"], target);
    assert_eq!(connected["protocol"], "ornova/0.2");
    assert_eq!(connected["session_id"], pending["session_id"]);
    wait_connected(&host, pending["session_id"].as_str().unwrap());
    for (role, e, peer) in [("host", &*host, &c), ("client", &*client, &h)] {
        let state = call(e, "status", json!({})).unwrap();
        assert_eq!(state["status"], "connected");
        assert_eq!(state["session_id"], pending["session_id"]);
        assert_eq!(state["control_session_id"], pending["session_id"]);
        assert_eq!(state["peer_device_id"], peer["device"]["device_id"]);
        assert_eq!(
            state["peer_public_key"],
            peer["device"]["identity_key"]["public_key"]
        );
        assert_eq!(state["grant"], "diagnostic_echo");
        let authenticated = e.authenticated_session().unwrap();
        assert_eq!(
            authenticated.session_id(),
            pending["session_id"].as_str().unwrap()
        );
        assert_eq!(
            authenticated.route_id(),
            state["route_id"].as_str().unwrap()
        );
        let probe = call(e, "probe", json!({"message":"真实HTTPS → mTLS → probe"}))
            .unwrap_or_else(|error| panic!("{role} probe失败: {}", error.code));
        assert_eq!(probe["measurement_state"], "success");
        assert_eq!(probe["session_id"], pending["session_id"]);
        assert_eq!(probe["peer_device_id"], peer["device"]["device_id"]);
        assert!(probe["rtt_ms"].as_f64().unwrap() >= 0.0);
    }
    let reference = client.authenticated_session().unwrap();
    assert_eq!(reference.grant(), "diagnostic_echo");
    reference.validate().unwrap();
    let renewal_deadline = Instant::now() + Duration::from_secs(40);
    loop {
        let state = cp(&host, json!({"op":"status","profile_id":"a"}));
        assert_eq!(state["listening_until"], initial_lease["listening_until"]);
        if state["lease"]["lease_expires_at"].as_u64().unwrap()
            > initial_lease["lease_expires_at"].as_u64().unwrap()
        {
            break;
        }
        assert!(Instant::now() < renewal_deadline, "租约没有按真实时间续期");
        thread::sleep(Duration::from_millis(100));
    }
    reference.validate().unwrap();
    // 撤销目标在服务器使其设备token失效，双方的认证引用和连接均应停止。
    cp(
        &client,
        json!({"op":"revoke","profile_id":"a","device_id":target}),
    );
    let end = Instant::now() + Duration::from_secs(10);
    while call(&host, "status", json!({})).unwrap()["status"] == "connected" {
        assert!(Instant::now() < end);
        thread::sleep(Duration::from_millis(50));
    }
    assert!(reference.validate().is_err());
    let start = Instant::now();
    cp(&client, json!({"op":"logout","profile_id":"a"}));
    assert!(start.elapsed() < Duration::from_secs(1));
    let invalidated = call(
        &client,
        "connect",
        json!({"route_id":selected,"target_device_id":target}),
    )
    .unwrap_err();
    assert!(matches!(
        invalidated.code.as_str(),
        "route_unavailable" | "route_expired"
    ));
    assert_eq!(
        cp(&client, json!({"op":"status","profile_id":"b"}))["registered"],
        true
    );
    assert_eq!(
        cp(&client, json!({"op":"list","profile_id":"b"}))["items"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
    host.shutdown();
    client.shutdown();
}
