// SPDX-License-Identifier: AGPL-3.0-only
#![allow(dead_code)]
use oreach_core::{media::*, tailnet_media::TailnetMediaOwner, Engine};
use oreach_media_api::*;
use oreach_tunnel::Config;
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    sync::Arc,
    thread,
    time::{Duration, Instant},
};
struct Platform;
impl PlatformAccess for Platform {
    fn surface(&self, _: SurfaceId) -> MediaResult<Box<dyn PlatformHold>> {
        Err(unavailable())
    }
    fn capture(&self, _: CaptureId) -> MediaResult<Box<dyn PlatformHold>> {
        Err(unavailable())
    }
}
fn unavailable() -> MediaError {
    MediaError {
        code: MediaErrorCode::Unsupported,
        stage: MediaStage::Authorization,
        detail: "授权字节测试不提供平台呈现".into(),
        retryable: false,
        upstream_code: None,
    }
}
pub fn cloud() {
    assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
    assert_eq!(
        std::env::var("OREACH_MEDIA_CLOUD_ACK").as_deref(),
        Ok("hosted-runner")
    );
}
pub fn request(engine: &Engine, op: &str, input: Value) -> Value {
    serde_json::from_str(&engine.request(op, &input.to_string()).unwrap()).unwrap()
}
pub fn wait<T>(budget: Duration, mut read: impl FnMut() -> Option<T>) -> T {
    let deadline = Instant::now() + budget;
    loop {
        if let Some(value) = read() {
            return value;
        }
        assert!(Instant::now() < deadline, "真实Tailnet等待超时");
        thread::sleep(Duration::from_millis(20));
    }
}
/// 只经官方控制服务下发故障；排队回执和真实netmap移除分别核对。
pub fn remove_peer(engine: &Engine, recipient: &str, peer: &str) {
    cloud();
    let path = PathBuf::from(
        std::env::var_os("OREACH_TSNET_PEER_REMOVAL").expect("必须使用Tailnet testcontrol入口"),
    );
    let snapshot = request(engine, "tailscale", json!({"op":"snapshot"}));
    assert!(snapshot["peers"]
        .as_array()
        .unwrap()
        .iter()
        .any(|p| p["id"] == peer));
    let fault = json!({"recipient":recipient,"remove_peer":peer});
    let temporary = path.with_extension("json.tmp");
    std::fs::write(&temporary, serde_json::to_vec(&fault).unwrap()).unwrap();
    std::fs::rename(temporary, &path).unwrap();
    let started = Instant::now();
    let acknowledgement = path.with_extension("json.applied");
    let deadline = started + Duration::from_secs(8);
    loop {
        let applied = std::fs::read(&acknowledgement)
            .ok()
            .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
            .is_some_and(|value| value == fault);
        let snapshot = request(engine, "tailscale", json!({"op":"snapshot"}));
        let removed = !snapshot["peers"]
            .as_array()
            .unwrap()
            .iter()
            .any(|p| p["id"] == peer);
        if applied && removed {
            println!(
                "fault88 netmap_removed recipient={recipient} peer={peer} elapsed_ms={}",
                started.elapsed().as_millis()
            );
            break;
        }
        assert!(Instant::now() < deadline, "PeersRemoved未实际到达: recipient={recipient} peer={peer} enqueued={applied} removed={removed}");
        thread::sleep(Duration::from_millis(20));
    }
    std::fs::remove_file(path).unwrap();
    std::fs::remove_file(acknowledgement).unwrap();
}

pub fn wait_revoked(owner: &TailnetMediaOwner, budget: Duration) {
    let deadline = Instant::now() + budget;
    // 只观察已领取lease，不能靠owner.validate主动refresh掩盖后台维护遗漏。
    while owner.lease().validate().is_ok() {
        assert!(
            Instant::now() < deadline,
            "netmap已移除但租约未撤销: {}",
            owner.snapshot()
        );
        thread::sleep(Duration::from_millis(20));
    }
    assert!(owner.validate().is_err());
    assert!(owner.binding().is_err());
    assert_eq!(owner.snapshot()["status"], "media_terminated");
}

pub struct Pair {
    pub host: Engine,
    pub client: Engine,
    pub host_peer: String,
    pub client_peer: String,
    pub port: u16,
}
impl Pair {
    pub fn new() -> Self {
        Self::with_platform(Arc::new(Platform))
    }
    pub fn with_platform(platform: Arc<dyn PlatformAccess>) -> Self {
        cloud();
        let library = PathBuf::from(std::env::var_os("OREACH_TSNET_TEST_LIBRARY").unwrap());
        let control = std::env::var("OREACH_TSNET_TEST_CONTROL").unwrap();
        let key = zeroize::Zeroizing::new(std::env::var("OREACH_TSNET_TEST_AUTH_KEY").unwrap());
        let root = PathBuf::from(std::env::var_os("RUNNER_TEMP").unwrap()).join(format!(
            "consent79-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        std::fs::create_dir_all(&root).unwrap();
        let create = |name: &str| {
            let engine = Engine::new(None).unwrap();
            engine
                .attach_media(MediaManager::new(platform.clone()))
                .unwrap();
            engine
                .configure_tailscale(
                    library.clone(),
                    Config {
                        state_dir: root.join(name).to_string_lossy().into_owned(),
                        hostname: name.into(),
                        control_url: Some(control.clone()),
                    },
                )
                .unwrap();
            request(&engine, "tailscale", json!({"op":"initialize"}));
            request(
                &engine,
                "tailscale",
                json!({"op":"login_auth_key","auth_key":key.as_str(),"timeout_ms":30000}),
            );
            engine
        };
        let host = create("consent-host");
        let client = create("consent-client");
        let (host_peer, client_peer) = wait(Duration::from_secs(45), || {
            let h = request(&host, "tailscale", json!({"op":"snapshot"}));
            let c = request(&client, "tailscale", json!({"op":"snapshot"}));
            let find =
                |s: &Value, other: &Value| {
                    s["peers"]
                        .as_array()
                        .unwrap()
                        .iter()
                        .find(|p| {
                            p["online"] == true
                                && p["addresses"].as_array().unwrap().iter().any(|a| {
                                    other["local_addresses"].as_array().unwrap().contains(a)
                                })
                        })
                        .map(|p| p["id"].as_str().unwrap().to_owned())
                };
            Some((find(&h, &c)?, find(&c, &h)?))
        });
        assert_eq!(
            request(&host, "tailscale", json!({"op":"snapshot"}))["self"]["id"],
            client_peer
        );
        assert_eq!(
            request(&client, "tailscale", json!({"op":"snapshot"}))["self"]["id"],
            host_peer
        );
        assert_eq!(
            request(&host, "tailnet_media", json!({"op":"sessions"}))["listening"],
            false
        );
        let listener = request(&host, "tailnet_media", json!({"op":"listen","port":0}));
        let status = request(&host, "tailnet_media", json!({"op":"sessions"}));
        assert_eq!(status["listening"], true);
        assert_eq!(status["address"], listener["address"]);
        let port = listener["address"]
            .as_str()
            .unwrap()
            .parse::<std::net::SocketAddr>()
            .unwrap()
            .port();
        Self {
            host,
            client,
            host_peer,
            client_peer,
            port,
        }
    }
    pub fn route(&self, grant: &str) -> Value {
        request(&self.client,"routes",json!({"target_device_id":self.client_peer,"include_tailscale":true,"tailscale_port":self.port,"tailscale_network":"tcp","requested_grant":grant}))["routes"][0].clone()
    }
    pub fn begin(&self) -> (Value, Value) {
        let route = self.route("media_session");
        assert_eq!(route["grant"], "media_session");
        assert_eq!(route["source"], "tailscale");
        let started = request(
            &self.client,
            "connect",
            json!({"route_id":route["route_id"],"target_device_id":self.client_peer,"requested_grant":"media_session","user_confirmed":true}),
        );
        let pending = self.pending(started["session_id"].as_str().unwrap());
        (started, pending)
    }
    pub fn pending(&self, id: &str) -> Value {
        wait(Duration::from_secs(10), || {
            request(&self.host, "tailnet_media", json!({"op":"sessions"}))["sessions"]
                .as_array()
                .unwrap()
                .iter()
                .find(|s| s["session_id"] == id && s["state"] == "pending")
                .cloned()
        })
    }
    pub fn accept(&self, pending: &Value) -> Value {
        request(
            &self.host,
            "tailnet_media",
            json!({"op":"accept","session_id":pending["session_id"],"expected_revision":pending["revision"],"expected_peer_id":pending["peer_id"],"expected_grant":"media_session","user_confirmed":true}),
        )
    }
    pub fn state(engine: &Engine, id: &str) -> Value {
        request(engine, "tailnet_media", json!({"op":"get","session_id":id}))
    }
    pub fn wait_expired_state(host: &Engine, client: &Engine, id: &str, budget: Duration) -> Value {
        let started = Instant::now();
        let deadline = started + budget;
        loop {
            let host_state = Self::state(host, id);
            let client_state = Self::state(client, id);
            let elapsed_ms = started.elapsed().as_millis();
            if host_state["state"] == "expired" && client_state["state"] == "expired" {
                for state in [&host_state, &client_state] {
                    assert_eq!(state["status"], "media_terminated");
                    assert_eq!(state["error"], "authorization_expired");
                    assert_eq!(state["revision"], 2);
                }
                println!(
                    "tailnet_pending_expiry_evidence={}",
                    json!({"host":{"state":host_state["state"],"status":host_state["status"],
                        "revision":host_state.get("revision"),"expires_at":host_state.get("expires_at"),
                        "error":host_state.get("error")},
                        "client":{"state":client_state["state"],"status":client_state["status"],
                        "revision":client_state.get("revision"),"expires_at":client_state.get("expires_at"),
                        "error":client_state.get("error")},"elapsed_ms":elapsed_ms})
                );
                return host_state;
            }
            if Instant::now() >= deadline {
                panic!(
                    "Tailnet pending未观察到expired: host={} client={} elapsed_ms={elapsed_ms}",
                    json!({"state":host_state.get("state"),"status":host_state.get("status"),
                        "revision":host_state.get("revision"),"expires_at":host_state.get("expires_at"),
                        "error":host_state.get("error")}),
                    json!({"state":client_state.get("state"),"status":client_state.get("status"),
                        "revision":client_state.get("revision"),"expires_at":client_state.get("expires_at"),
                        "error":client_state.get("error")})
                );
            }
            thread::sleep(Duration::from_millis(20));
        }
    }
    pub fn owners(
        &self,
        started: &Value,
        pending: &Value,
    ) -> (TailnetMediaOwner, TailnetMediaOwner) {
        let id = started["session_id"].as_str().unwrap();
        wait(Duration::from_secs(10), || {
            (Self::state(&self.client, id)["status"] == "media_authorized"
                && Self::state(&self.host, id)["status"] == "media_authorized")
                .then_some(())
        });
        let host = self
            .host
            .take_tailnet_media(pending["route_id"].as_str().unwrap())
            .unwrap();
        let client = self
            .client
            .take_tailnet_media(started["route_id"].as_str().unwrap())
            .unwrap();
        assert!(self
            .host
            .take_tailnet_media(pending["route_id"].as_str().unwrap())
            .is_err());
        assert_eq!(host.lease().descriptor().id, client.lease().descriptor().id);
        assert_eq!(host.role(), MediaRole::Host);
        assert_eq!(client.role(), MediaRole::Client);
        (host, client)
    }
    pub fn approved(&self) -> (TailnetMediaOwner, TailnetMediaOwner) {
        let (s, p) = self.begin();
        self.accept(&p);
        self.owners(&s, &p)
    }
}
impl Drop for Pair {
    fn drop(&mut self) {
        self.host.shutdown();
        self.client.shutdown();
    }
}
