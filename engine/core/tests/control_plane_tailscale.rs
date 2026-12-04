// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::Engine;
use oreach_tunnel::{Config, TunnelEngine};
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    thread,
    time::{Duration, Instant},
};
use zeroize::Zeroizing;
fn request(e: &Engine, op: &str, v: Value) -> Value {
    serde_json::from_str(&e.request(op, &v.to_string()).unwrap()).unwrap()
}
#[test]
#[ignore = "GitHub须提供42原生库与官方testcontrol测试实例及临时auth key"]
fn actual_core_tailscale_route_dials_native_socket_and_logout_invalidates_route() {
    assert_eq!(std::env::var("CI").as_deref(), Ok("true"));
    let library = PathBuf::from(std::env::var_os("OREACH_TSNET_TEST_LIBRARY").unwrap());
    let control = std::env::var("OREACH_TSNET_TEST_CONTROL").unwrap();
    let key = Zeroizing::new(std::env::var("OREACH_TSNET_TEST_AUTH_KEY").unwrap());
    let root = PathBuf::from(std::env::var_os("RUNNER_TEMP").unwrap())
        .join(format!("core-ts49-{}", std::process::id()));
    std::fs::create_dir_all(&root).unwrap();
    let config = |name: &str| Config {
        state_dir: root.join(name).to_string_lossy().into_owned(),
        hostname: name.into(),
        control_url: Some(control.clone()),
    };
    let e = Engine::new(None).unwrap();
    e.configure_tailscale(library.clone(), config("client"))
        .unwrap();
    request(&e, "tailscale", json!({"op":"initialize"}));
    request(
        &e,
        "tailscale",
        json!({"op":"login_auth_key","auth_key":key.as_str()}),
    );
    let runtime = TunnelEngine::load(library).unwrap();
    let host = runtime.create(&config("host")).unwrap();
    host.start(10000, None).unwrap();
    host.login_auth_key(&key, 10000, None).unwrap();
    let deadline = Instant::now() + Duration::from_secs(45);
    let (peer, host_state) = loop {
        let h = host.snapshot(1000).unwrap();
        let c = request(&e, "tailscale", json!({"op":"snapshot"}));
        if h.logged_in && c["logged_in"] == true {
            if let Some(peer) = c["peers"].as_array().unwrap().iter().find(|p| {
                p["addresses"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|a| h.local_addresses.iter().any(|b| a == b))
            }) {
                break (peer["id"].as_str().unwrap().to_owned(), h);
            }
        }
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(100));
    };
    assert!(!host_state.local_addresses.is_empty());
    let listener = host.listen_udp(None, 0, 1000).unwrap();
    let port = listener
        .local_address
        .parse::<std::net::SocketAddr>()
        .unwrap()
        .port();
    let ping = request(&e, "tailscale", json!({"op":"ping","peer_id":peer}));
    assert!(ping["rtt_ms"].as_f64().is_some());
    let choices = request(
        &e,
        "routes",
        json!({"target_device_id":peer,"include_tailscale":true,"tailscale_port":port}),
    );
    let id = choices["routes"][0]["route_id"].as_str().unwrap();
    let connected = request(
        &e,
        "connect",
        json!({"route_id":id,"target_device_id":peer}),
    );
    assert_eq!(connected["status"], "transport_ready");
    assert_eq!(connected["media_ready"], false);
    let socket = e.tailscale_socket(id).unwrap();
    socket.write(b"core ts route", None, 3000, None).unwrap();
    let mut buffer = [0; 128];
    let got = listener.read(&mut buffer, 3000, None).unwrap();
    assert_eq!(&buffer[..got.count], b"core ts route");
    listener
        .write(&buffer[..got.count], Some(&got.from), 3000, None)
        .unwrap();
    let got = socket.read(&mut buffer, 3000, None).unwrap();
    assert_eq!(&buffer[..got.count], b"core ts route");
    request(&e, "tailscale", json!({"op":"logout"}));
    assert!(e.tailscale_socket(id).is_err());
    let invalidated = e
        .request(
            "connect",
            &json!({"route_id":id,"target_device_id":peer}).to_string(),
        )
        .unwrap_err();
    assert!(matches!(
        invalidated.code.as_str(),
        "route_unavailable" | "route_expired"
    ));
    host.stop(1000).unwrap();
    e.shutdown();
}
