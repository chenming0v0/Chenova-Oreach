// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/control_media.rs"]
mod control;
#[path = "../../../tests/media/manager/support.rs"]
mod media_support;
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use control::*;
use oreach_core::media::RouteTransport;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{fs::OpenOptions, io::Write, time::Duration};

fn checkpoint(stage: &str, id: &str) {
    let path = std::env::var("OREACH_TICKETED_ENGINE_EVENTS").unwrap();
    let mut output = OpenOptions::new().append(true).open(path).unwrap();
    writeln!(
        output,
        "{}",
        json!({"stage":stage,"session_sha256":format!("{:x}", Sha256::digest(id)),
            "time":std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_secs_f64()})
    )
    .unwrap();
}

fn session_datagram(sender: &RouteTransport, receiver: &mut RouteTransport, payload: &[u8]) {
    sender.session.send_datagram(payload).unwrap();
    assert_eq!(
        receiver
            .datagrams
            .read_datagram(Duration::from_secs(2))
            .unwrap(),
        payload
    );
}

fn establish(pair: &Pair, label: &str, key: u8) -> (Value, RouteTransport, RouteTransport) {
    let route = pair.route("media_session");
    assert_eq!(
        call(
            &pair.client,
            "connect",
            json!({"route_id":route,"target_device_id":pair.target,"requested_grant":"media_session"})
        )
        .unwrap_err()
        .code,
        "permission_denied"
    );
    let joining = pair.connect(&route, "media_session");
    let pending = pair.pending();
    assert_eq!(pending["requested_grant"], "media_session");
    assert_eq!(
        call(
            &pair.host,
            "control_plane",
            pair.approval(&pending, Some("diagnostic_echo"), key)
        )
        .unwrap_err()
        .code,
        "permission_denied"
    );
    cp(
        &pair.host,
        pair.approval(&pending, Some("media_session"), key),
    );
    let client = joining.join().unwrap().unwrap();
    wait_for(Duration::from_secs(10), || {
        call(&pair.host, "status", json!({})).unwrap()["status"] == "media_authorized"
    });
    let host = call(&pair.host, "status", json!({})).unwrap();
    let id = pending["session_id"].as_str().unwrap();
    for value in [&host, &client] {
        assert_eq!(value["status"], "media_authorized");
        assert_eq!(value["grant"], "media_session");
        assert_eq!(value["session_id"], id);
        assert_eq!(value["media_ready"], false);
    }
    let mut ct = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let mut ht = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    // 该引用由生产 established::serve 从真实 DirectSession 的 TLS 身份构建。
    for (engine, peer, state) in [
        (&pair.client, &pair.host, &client),
        (&pair.host, &pair.client, &host),
    ] {
        let reference = engine.authenticated_session().unwrap();
        let peer = call(peer, "info", json!({})).unwrap();
        reference.validate().unwrap();
        assert_eq!(reference.session_id(), id);
        assert_eq!(reference.grant(), "media_session");
        assert_eq!(reference.route_id(), state["route_id"].as_str().unwrap());
        assert_eq!(
            reference.peer_device_id(),
            peer["device_id"].as_str().unwrap()
        );
        assert_eq!(
            URL_SAFE_NO_PAD.encode(reference.peer_public_key()),
            peer["public_key"].as_str().unwrap()
        );
    }
    for transport in [&ct, &ht] {
        transport.lease.validate().unwrap();
        assert_eq!(transport.lease.descriptor().id, id);
    }
    // 载荷绑定本次会话和方向，旧会话的排队数据不能满足新会话断言。
    session_datagram(&ct, &mut ht, format!("{id}:client-host").as_bytes());
    session_datagram(&ht, &mut ct, format!("{id}:host-client").as_bytes());
    checkpoint(label, id);
    (client, ct, ht)
}

fn assert_closed(pair: &Pair, ct: &RouteTransport, ht: &RouteTransport) {
    revoked(&[&ct.lease, &ht.lease]);
    // QUIC关闭可先使租约失效；引用由独立工作线程撤销，须在同一等待窗口确认。
    wait_for(Duration::from_secs(10), || {
        ct.session.cancel_handle().is_cancelled()
            && ht.session.cancel_handle().is_cancelled()
            && pair.client.authenticated_session().is_err()
            && pair.host.authenticated_session().is_err()
    });
    for transport in [ct, ht] {
        assert!(transport
            .session
            .send_datagram(b"after-revocation")
            .is_err());
        assert!(transport
            .session
            .open_bi(Duration::from_millis(200))
            .is_err());
    }
    assert!(pair.client.authenticated_session().is_err());
    assert!(pair.host.authenticated_session().is_err());
}

fn close(pair: &Pair, state: &Value, ct: &RouteTransport, ht: &RouteTransport, label: &str) {
    let id = state["session_id"].as_str().unwrap();
    let references = [
        pair.client.authenticated_session().unwrap(),
        pair.host.authenticated_session().unwrap(),
    ];
    cp(
        &pair.client,
        json!({"op":"close","profile_id":"media65","session_id":id,"reason":"user_cancelled"}),
    );
    assert_closed(pair, ct, ht);
    for reference in references {
        assert!(reference.validate().is_err());
    }
    assert!(pair
        .client
        .take_media_transport(state["route_id"].as_str().unwrap())
        .is_err());
    checkpoint(label, id);
    for engine in [&pair.client, &pair.host] {
        call(engine, "disconnect", json!({})).unwrap();
    }
}

#[test]
#[ignore = "仅由 GitHub-hosted ticketed_punch_run.py 启动真实 CF/Rust/抓包后执行"]
fn ticketed_punch_clients_approve_quic_cancel_revoke_and_replay() {
    let pair = Pair::new("ticketed329");
    // 未批准时取消，不能产生签票、候选或已认证 transport。
    let route = pair.route("media_session");
    let joining = pair.connect(&route, "media_session");
    let pending = pair.pending();
    cp(
        &pair.client,
        json!({"op":"close","profile_id":"media65","session_id":pending["session_id"],"reason":"user_cancelled"}),
    );
    assert!(matches!(
        joining.join().unwrap().unwrap_err().code.as_str(),
        "cancelled" | "authorization_denied"
    ));
    assert!(pair.client.authenticated_session().is_err());
    assert!(pair.host.authenticated_session().is_err());
    assert!(pair.client.take_media_transport(&route).is_err());
    assert!(call(
        &pair.host,
        "control_plane",
        pair.approval(&pending, Some("media_session"), 90)
    )
    .is_err());
    checkpoint("pending_cancelled", pending["session_id"].as_str().unwrap());
    call(&pair.client, "disconnect", json!({})).unwrap();

    // 在自然票据窗口开头开始，给第二会话的仍有效原响应重放留足时间。
    while ornova::invite::unix_time().unwrap() % 30 > 1 {
        std::thread::sleep(Duration::from_millis(100));
    }
    let (first, ct, ht) = establish(&pair, "primary_authorized", 91);
    close(&pair, &first, &ct, &ht, "primary_closed");
    drop((ct, ht));

    // 故障代理仅重放第一会话的真实原始签票响应；不会生成或改写票据。
    let replay = Fault::set(json!({"mode":"replay_grant","session_id":first["session_id"]}));
    let (second, ct, ht) = establish(&pair, "replay_fallback_authorized", 92);
    assert_ne!(first["session_id"], second["session_id"]);
    drop(replay);
    close(&pair, &second, &ct, &ht, "replay_closed");
    drop((ct, ht));

    let (third, ct, ht) = establish(&pair, "revoke_authorized", 93);
    let references = [
        pair.client.authenticated_session().unwrap(),
        pair.host.authenticated_session().unwrap(),
    ];
    cp(
        &pair.client,
        json!({"op":"revoke","profile_id":"media65","device_id":pair.target}),
    );
    assert_closed(&pair, &ct, &ht);
    for reference in references {
        assert!(reference.validate().is_err());
    }
    checkpoint("device_revoked", third["session_id"].as_str().unwrap());
    drop((ct, ht));
    pair.shutdown();
    // 携票是否真正发生由外部 HTTP/UDP 证据严格判定，单独的 Rust 通过不代表携票通过。
    checkpoint("engines_shutdown", "");
}
