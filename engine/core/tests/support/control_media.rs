// SPDX-License-Identifier: AGPL-3.0-only
#![allow(dead_code)]
use crate::media_support;
use oreach_core::{media::MediaManager, Engine, Error};
use serde_json::{json, Value};
use std::{
    sync::Arc,
    thread,
    time::{Duration, Instant},
};
pub fn call(e: &Engine, op: &str, v: Value) -> Result<Value, Error> {
    e.request(op, &v.to_string())
        .map(|s| serde_json::from_str(&s).unwrap())
}
pub fn cp(e: &Engine, v: Value) -> Value {
    call(e, "control_plane", v).unwrap()
}
fn required_env(name: &str) -> String {
    let value = std::env::var(name).unwrap_or_else(|error| {
        panic!("真实Onexus relay测试缺少必需环境变量 {name} ({error})；请由GitHub-hosted run_cloud.py启动服务并提供该变量")
    });
    assert!(
        !value.trim().is_empty(),
        "真实Onexus relay测试环境变量 {name} 为空；请由GitHub-hosted run_cloud.py提供有效值"
    );
    value
}
pub fn source() -> Value {
    json!({
        "profile_id": "media65",
        "url": required_env("OREACH_TEST_URL"),
        "fingerprint": required_env("OREACH_TEST_PIN")
    })
}
pub struct Pair {
    pub host: Arc<Engine>,
    pub client: Arc<Engine>,
    pub host_manager: MediaManager,
    pub client_manager: MediaManager,
    pub target: String,
    pub client_key: String,
}
impl Pair {
    pub fn new(user: &str) -> Self {
        media_support::cloud();
        let host = Arc::new(Engine::new(None).unwrap());
        let client = Arc::new(Engine::new(None).unwrap());
        let host_manager = MediaManager::new(media_support::Platform::new());
        let client_manager = MediaManager::new(media_support::Platform::new());
        host.attach_media(host_manager.clone()).unwrap();
        client.attach_media(client_manager.clone()).unwrap();
        let mut account = source();
        account.as_object_mut().unwrap().remove("profile_id");
        account["method"] = json!("POST");
        account["path"] = json!("/v0/auth/register");
        account["body"] = json!({"username":user,"password":"Ci-only-password-65-strong"});
        call(&host, "backend", account).unwrap();
        let register = |e: &Engine| {
            cp(
                e,
                json!({"op":"register","source":source(),"username":user,"password":"Ci-only-password-65-strong","display_name":"Media65 cloud","platform":"windows"}),
            )
        };
        let h = register(&host);
        let c = register(&client);
        cp(
            &host,
            json!({"op":"listen","profile_id":"media65","listen_window_seconds":120}),
        );
        Self {
            host,
            client,
            host_manager,
            client_manager,
            target: h["device"]["device_id"].as_str().unwrap().into(),
            client_key: c["device"]["identity_key"]["public_key"]
                .as_str()
                .unwrap()
                .into(),
        }
    }
    pub fn route(&self, grant: &str) -> String {
        let v = call(
            &self.client,
            "routes",
            json!({"target_device_id":self.target,"sources":[source()],"requested_grant":grant}),
        )
        .unwrap();
        assert_eq!(v["routes"][0]["available"], true, "{v}");
        assert_eq!(v["routes"][0]["grant"], grant);
        v["routes"][0]["route_id"].as_str().unwrap().into()
    }
    pub fn connect(&self, route: &str, grant: &str) -> thread::JoinHandle<Result<Value, Error>> {
        let c = self.client.clone();
        let request = json!({"route_id":route,"target_device_id":self.target,"requested_grant":grant,"user_confirmed":true,"bind_addr":"127.0.0.1:0"});
        thread::spawn(move || call(&c, "connect", request))
    }
    pub fn pending(&self) -> Value {
        let end = Instant::now() + Duration::from_secs(25);
        loop {
            let values = cp(&self.host, json!({"op":"sessions","profile_id":"media65"}));
            if let Some(v) = values["items"]
                .as_array()
                .unwrap()
                .iter()
                .find(|v| v["state"] == "pending")
            {
                return v.clone();
            }
            assert!(Instant::now() < end, "等待媒体申请超时");
            thread::sleep(Duration::from_millis(50));
        }
    }
    pub fn approval(&self, pending: &Value, grant: Option<&str>, key: u8) -> Value {
        let mut v = json!({"op":"accept","profile_id":"media65","session_id":pending["session_id"],"expected_revision":pending["revision"],"expected_peer_public_key":self.client_key,"user_confirmed":true,"idempotency_key":format!("{key:02x}").repeat(16),"bind_addr":"127.0.0.1:0"});
        if let Some(grant) = grant {
            v["expected_grant"] = json!(grant);
        }
        v
    }
    pub fn establish(&self) -> (Value, Value) {
        let route = self.route("media_session");
        let joining = self.connect(&route, "media_session");
        let pending = self.pending();
        assert_eq!(pending["requested_grant"], "media_session");
        cp(
            &self.host,
            self.approval(&pending, Some("media_session"), 65),
        );
        let client = joining.join().unwrap().unwrap();
        media_support::wait(|| {
            call(&self.host, "status", json!({})).unwrap()["status"] == "media_authorized"
        });
        let host = call(&self.host, "status", json!({})).unwrap();
        for value in [&host, &client] {
            assert_eq!(value["grant"], "media_session");
            assert_eq!(value["status"], "media_authorized");
            assert_eq!(value["session_id"], pending["session_id"]);
            assert_eq!(value["media_ready"], false);
        }
        (host, client)
    }
    pub fn shutdown(&self) {
        call(&self.client, "disconnect", json!({})).unwrap();
        call(&self.host, "disconnect", json!({})).unwrap();
        for manager in [&self.client_manager, &self.host_manager] {
            let end = Instant::now() + Duration::from_secs(6);
            loop {
                if manager.shutdown().is_ok() {
                    break;
                }
                assert!(Instant::now() < end);
                thread::sleep(Duration::from_millis(20));
            }
        }
        self.host.shutdown();
        self.client.shutdown();
    }
}
pub fn revoked(leases: &[&oreach_media_api::SessionLease]) {
    let end = Instant::now() + Duration::from_secs(15);
    while leases.iter().any(|l| l.validate().is_ok()) {
        assert!(Instant::now() < end, "媒体租约未撤销");
        thread::sleep(Duration::from_millis(25));
    }
}

/// 仅驱动云端测试HTTPS代理；生产Engine无故障注入入口。
pub struct Fault;
impl Fault {
    pub fn set(value: Value) -> Self {
        media_support::cloud();
        let path = std::path::PathBuf::from(required_env("OREACH_TEST_FAULT_FILE"));
        let temporary = path.with_extension("next");
        std::fs::write(&temporary, serde_json::to_vec(&value).unwrap()).unwrap();
        std::fs::rename(temporary, path).unwrap();
        Self
    }
}
impl Drop for Fault {
    fn drop(&mut self) {
        let path = required_env("OREACH_TEST_FAULT_FILE");
        std::fs::write(path, "{}\n").unwrap();
    }
}
pub fn events() -> Vec<Value> {
    std::fs::read_to_string(required_env("OREACH_TEST_HTTP_EVENTS"))
        .unwrap()
        .lines()
        .filter_map(|line| serde_json::from_str(line).ok())
        .collect()
}
pub fn current(e: &Engine, id: &str) -> Value {
    let mut found = Value::Null;
    wait_for(Duration::from_secs(12), || {
        let page = cp(e, json!({"op":"sessions","profile_id":"media65"}));
        found = page["items"]
            .as_array()
            .unwrap()
            .iter()
            .find(|v| v["session_id"] == id && v["state"] != "pending")
            .cloned()
            .unwrap_or(Value::Null);
        !found.is_null()
    });
    found
}
pub fn wait_for(timeout: Duration, mut predicate: impl FnMut() -> bool) {
    let end = Instant::now() + timeout;
    while !predicate() {
        assert!(Instant::now() < end, "等待云端媒体断言超时");
        thread::sleep(Duration::from_millis(50));
    }
}
pub fn datagrams(
    c: &mut oreach_core::media::RouteTransport,
    h: &mut oreach_core::media::RouteTransport,
) {
    c.lease.validate().unwrap();
    h.lease.validate().unwrap();
    c.session.send_datagram(b"lease72-c-h").unwrap();
    assert_eq!(
        h.datagrams.read_datagram(Duration::from_secs(2)).unwrap(),
        b"lease72-c-h"
    );
    h.session.send_datagram(b"lease72-h-c").unwrap();
    assert_eq!(
        c.datagrams.read_datagram(Duration::from_secs(2)).unwrap(),
        b"lease72-h-c"
    );
}
