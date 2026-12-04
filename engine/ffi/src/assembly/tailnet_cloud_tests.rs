// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use oreach_core::media::MediaAdapters;
use std::{
    path::PathBuf,
    time::{Duration, Instant},
};

fn request(engine: &Engine, op: &str, value: Value) -> Value {
    serde_json::from_str(&engine.request(op.into(), value.to_string()).unwrap()).unwrap()
}
fn wait<T>(mut read: impl FnMut() -> Option<T>) -> T {
    let end = Instant::now() + Duration::from_secs(45);
    loop {
        if let Some(value) = read() {
            return value;
        }
        assert!(Instant::now() < end, "云端真实Tailnet等待超时");
        std::thread::sleep(Duration::from_millis(20));
    }
}
fn pair() -> (Arc<Engine>, Arc<Engine>, Value, Value) {
    assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
    assert_eq!(
        std::env::var("OREACH_MEDIA_CLOUD_ACK").as_deref(),
        Ok("hosted-runner")
    );
    let root = PathBuf::from(std::env::var_os("RUNNER_TEMP").unwrap()).join(format!(
        "ffi86-{}-{}",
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
            .configure_tailscale(
                PathBuf::from(std::env::var_os("OREACH_TSNET_TEST_LIBRARY").unwrap()),
                root.join(name).to_string_lossy().into_owned(),
                name.into(),
                Some(std::env::var("OREACH_TSNET_TEST_CONTROL").unwrap()),
            )
            .unwrap();
        request(&engine, "tailscale", json!({"op":"initialize"}));
        let key = zeroize::Zeroizing::new(std::env::var("OREACH_TSNET_TEST_AUTH_KEY").unwrap());
        request(
            &engine,
            "tailscale",
            json!({"op":"login_auth_key", "auth_key":key.as_str(), "timeout_ms":30000}),
        );
        engine
    };
    let host = create("ffi86-host");
    let client = create("ffi86-client");
    let peer = wait(|| {
        let h = request(&host, "tailscale", json!({"op":"snapshot"}));
        let c = request(&client, "tailscale", json!({"op":"snapshot"}));
        c["peers"]
            .as_array()?
            .iter()
            .find(|p| {
                p["online"] == true
                    && p["addresses"]
                        .as_array()
                        .unwrap()
                        .iter()
                        .any(|a| h["local_addresses"].as_array().unwrap().contains(a))
            })
            .map(|p| p["id"].clone())
    });
    let listener = request(&host, "tailnet_media", json!({"op":"listen", "port":0}));
    let port = listener["address"]
        .as_str()
        .unwrap()
        .parse::<std::net::SocketAddr>()
        .unwrap()
        .port();
    let route = request(
        &client,
        "routes",
        json!({"target_device_id":peer,"include_tailscale":true,
        "tailscale_network":"tcp", "tailscale_port":port, "requested_grant":"media_session"}),
    )["routes"][0]
        .clone();
    let started = request(
        &client,
        "connect",
        json!({"route_id":route["route_id"], "target_device_id":peer,
        "requested_grant":"media_session", "user_confirmed":true}),
    );
    let pending = wait(|| {
        request(&host, "tailnet_media", json!({"op":"sessions"}))["sessions"]
            .as_array()
            .unwrap()
            .iter()
            .find(|s| s["session_id"] == started["session_id"] && s["state"] == "pending")
            .cloned()
    });
    assert!(TailnetApproval::read(&host, &binding(&pending)).is_err());
    request(
        &host,
        "tailnet_media",
        json!({"op":"accept", "session_id":pending["session_id"],
        "expected_revision":pending["revision"], "expected_peer_id":pending["peer_id"],
        "expected_grant":"media_session", "user_confirmed":true}),
    );
    let get = json!({"op":"get", "session_id":started["session_id"]});
    let (h, c) = wait(|| {
        let h = request(&host, "tailnet_media", get.clone());
        let c = request(&client, "tailnet_media", get.clone());
        (h["status"] == "media_authorized" && c["status"] == "media_authorized").then_some((h, c))
    });
    (host, client, h, c)
}
fn binding(view: &Value) -> MediaRouteBinding {
    MediaRouteBinding {
        profile_id: String::new(),
        peer_public_key: String::new(),
        grant: "media_session".into(),
        route_id: view["route_id"].as_str().unwrap().into(),
        session_id: view["session_id"].as_str().unwrap().into(),
        peer_device_id: view["peer_id"].as_str().unwrap().into(),
        generation: view["generation"].as_u64().unwrap(),
        role: if view["role"] == "host" {
            PlatformMediaRole::Host
        } else {
            PlatformMediaRole::Client
        },
    }
}
#[test]
#[ignore = "仅GitHub hosted真实tsnet/testcontrol，验证FFI同Engine批准与owner"]
fn ffi_tailnet_claim_is_once_and_wrong_context_does_not_consume() {
    let (host, client, h, c) = pair();
    let mut wrong = binding(&h);
    wrong.role = PlatformMediaRole::Client;
    assert!(TailnetApproval::read(&host, &wrong).is_err());
    wrong = binding(&h);
    wrong.peer_device_id = "other-peer".into();
    assert!(TailnetApproval::read(&host, &wrong).is_err());
    let approved = TailnetApproval::read(&host, &binding(&h)).unwrap().unwrap();
    approved.claim(&host).unwrap();
    approved.validate(&host).unwrap();
    assert!(approved.claim(&host).is_err());
    assert!(host
        .take_tailnet_media(h["route_id"].as_str().unwrap())
        .is_err());
    let remote = TailnetApproval::read(&client, &binding(&c))
        .unwrap()
        .unwrap();
    remote.claim(&client).unwrap();
    assert_ne!(approved.namespace(), remote.namespace());
    approved.cancel();
    assert!(approved.check().is_err());
    wait(|| remote.check().err());
    host.shutdown_media().unwrap();
    client.shutdown_media().unwrap();
}
#[test]
#[ignore = "仅GitHub hosted真实tsnet，取消抢先领取与busy保留owner"]
fn ffi_tailnet_late_claim_is_cancelled_and_busy_keeps_owner() {
    let (host, client, h, _) = pair();
    let approved = TailnetApproval::read(&host, &binding(&h)).unwrap().unwrap();
    let ready = Arc::new(AtomicBool::new(false));
    let hook = ready.clone();
    host.configure_media(MediaAdapters {
        close_transport: Some(Arc::new(move || {
            let hook = hook.clone();
            Box::pin(async move {
                if hook.load(Ordering::Acquire) {
                    Ok(())
                } else {
                    Err(oreach_media_api::MediaError {
                        code: Code::Busy,
                        stage: oreach_media_api::MediaStage::Stop,
                        detail: "云端测试回收未完成".into(),
                        retryable: true,
                        upstream_code: None,
                    })
                }
            })
        })),
        ..Default::default()
    })
    .unwrap();
    approved.cancel();
    approved.claim(&host).unwrap();
    assert!(approved.owner().unwrap().validate().is_err());
    assert!(host.shutdown_media().is_err());
    assert_eq!(
        approved.owner().unwrap().route_id(),
        h["route_id"].as_str().unwrap()
    );
    ready.store(true, Ordering::Release);
    wait(|| host.shutdown_media().ok());
    client.shutdown_media().unwrap();
}
