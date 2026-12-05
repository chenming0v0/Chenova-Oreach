// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/control_media.rs"]
mod control;
#[path = "../../../tests/media/manager/support.rs"]
mod media_support;
use control::{call, cp, wait_for};
use oreach_core::{
    media::{HostHooks, MediaAdapters, MediaManager},
    Engine,
};
use serde_json::{json, Value};
use std::{sync::Arc, time::Duration};

fn register(engine: &Engine, profile: &str, url: &str, pin: &str, name: &str, host: bool) {
    let password = "Integration-Password-42";
    call(engine,"backend",json!({"url":url,"fingerprint":pin,"method":"POST","path":"/v0/auth/register","body":{"username":name,"password":password}})).unwrap();
    cp(
        engine,
        json!({"op":"register","source":{"profile_id":profile,"url":url,"fingerprint":pin},"username":name,"password":password,"display_name":"本地协助验证","platform":"windows","same_account_host":host}),
    );
}

#[test]
#[ignore = "需要两套临时 HTTPS 实例，使用回环地址和测试媒体适配器"]
fn assist_transports_expire_with_the_invitation() {
    let env = |name| std::env::var(name).unwrap();
    let host = Engine::new(None).unwrap();
    let client = Arc::new(Engine::new(None).unwrap());
    let kind = env("OREACH_TEST_ASSIST_PATH");
    let mut nodes = Vec::new();
    for (index, e) in [&host, &*client].into_iter().enumerate() {
        let manager = MediaManager::new(media_support::Platform::new());
        manager
            .configure(MediaAdapters {
                host: Some(Arc::new(media_support::ReadyHost)),
                client: Some(Arc::new(media_support::Client::default())),
                route: Some(Arc::new(media_support::Route::default())),
                route_kinds: vec![oreach_media_api::RouteKind::Quic],
                host_base_port: Some(47989),
                host_hooks: Some(Arc::new(HostHooks {
                    bind_route: Arc::new(|_, r| r.validate()),
                    pairing_completed: Arc::new(|_, _| Box::pin(async { Ok(()) })),
                })),
                ..Default::default()
            })
            .unwrap();
        e.attach_media(manager).unwrap();
        if kind == "tailscale" {
            let dir =
                std::path::PathBuf::from(env("OREACH_TEST_ASSIST_STATE")).join(index.to_string());
            e.configure_tailscale(
                env("OREACH_TEST_ASSIST_DLL").into(),
                oreach_tunnel::Config {
                    state_dir: dir.display().to_string(),
                    hostname: format!("assist-{index}"),
                    control_url: None,
                },
            )
            .unwrap();
            nodes.push(dir);
        }
    }
    register(
        &host,
        "home",
        &env("OREACH_TEST_URL"),
        &env("OREACH_TEST_PIN"),
        "guest_host",
        true,
    );
    register(
        &client,
        "home",
        &env("OREACH_TEST_URL"),
        &env("OREACH_TEST_PIN"),
        "helper_a",
        false,
    );
    if matches!(kind.as_str(), "line" | "relay") {
        register(
            &client,
            "line",
            &env("OREACH_TEST_URL2"),
            &env("OREACH_TEST_PIN2"),
            "line_owner",
            false,
        );
    }
    wait_for(Duration::from_secs(10), || {
        cp(&host, json!({"op":"status","profile_id":"home"}))["listening_until"]
            .as_u64()
            .unwrap_or(0)
            > 0
    });
    let invite = cp(&host, json!({"op":"issue_assist_code","profile_id":"home"}));
    let mut request = json!({"op":"assist","profile_id":"home","target_username":"guest_host","target_device_code":invite["verification_code"]});
    if kind != "main" {
        request["route_profile_id"] = json!(if kind == "relay" {
            "line"
        } else {
            kind.as_str()
        });
    }
    let joining = {
        let client = client.clone();
        let req = request.clone();
        std::thread::spawn(move || call(&client, "control_plane", req))
    };
    let mut incoming = Value::Null;
    wait_for(Duration::from_secs(20), || {
        let sessions = cp(&host, json!({"op":"sessions","profile_id":"home"}));
        incoming = sessions["items"]
            .as_array()
            .unwrap()
            .first()
            .cloned()
            .unwrap_or_default();
        incoming["state"] == "accepted"
    });
    let mut join = json!({"op":"join_same_account","session_id":incoming["session_id"],"expected_peer_public_key":incoming["initiator"]["identity_key"]["public_key"],"expected_revision":incoming["revision"],"profile_id":"home"});
    if kind != "tailscale" {
        join["bind_addr"] = json!("127.0.0.1:0");
    }
    cp(&host, join);
    let a = joining.join().unwrap().unwrap();
    wait_for(Duration::from_secs(10), || {
        call(&host, "status", json!({})).unwrap()["status"] == "media_authorized"
    });
    let b = call(&host, "status", json!({})).unwrap();
    assert_eq!(a["session_id"], b["session_id"]);
    assert_eq!(a["role"], "client");
    assert_eq!(b["role"], "host");
    assert_eq!(
        a["path"],
        if kind == "tailscale" {
            "tailcat"
        } else if kind == "relay" {
            "relay-quic"
        } else {
            "direct-quic"
        }
    );
    if let Ok(seconds) = std::env::var("OREACH_TEST_ASSIST_HOLD_SECONDS") {
        std::thread::sleep(Duration::from_secs(seconds.parse().unwrap()));
        assert!(client.authenticated_session().is_ok() && host.authenticated_session().is_ok());
    }
    let a_stream = client
        .take_media_transport(a["route_id"].as_str().unwrap())
        .unwrap();
    let mut b_stream = host
        .take_media_transport(b["route_id"].as_str().unwrap())
        .unwrap();
    for size in [16, 1200] {
        let payload = vec![5; size];
        a_stream.session.send_datagram(&payload).unwrap();
        assert_eq!(
            b_stream
                .datagrams
                .read_datagram(Duration::from_secs(4))
                .unwrap(),
            payload
        );
    }
    let mut send = b_stream.session.open_bi(Duration::from_secs(2)).unwrap();
    send.write(b"input-response").unwrap();
    send.finish().unwrap();
    let mut incoming_stream = a_stream
        .incoming
        .take(
            Duration::from_secs(2),
            &TransportCancel(a_stream.session.cancel_handle()),
        )
        .unwrap();
    let mut receive = incoming_stream.accept_bi(Duration::from_secs(3)).unwrap();
    assert_eq!(read_exact(&mut receive, 14), b"input-response");
    call(&client, "disconnect", json!({})).unwrap();
    control::revoked(&[&a_stream.lease, &b_stream.lease]);
    assert!(call(&client, "control_plane", request).is_err());
    host.shutdown();
    client.shutdown();
    assert!(nodes.iter().all(|p| !p.exists()));
}

struct TransportCancel(ornova::CancelHandle);
impl oreach_media_api::Cancellation for TransportCancel {
    fn cancel(&self) {
        self.0.cancel();
    }
    fn is_cancelled(&self) -> bool {
        self.0.is_cancelled()
    }
}

fn read_exact(stream: &mut ornova::MediaStream, count: usize) -> Vec<u8> {
    let mut bytes = Vec::new();
    while bytes.len() < count {
        bytes.extend(stream.read(Duration::from_secs(2)).unwrap().unwrap());
    }
    assert_eq!(bytes.len(), count);
    bytes
}
