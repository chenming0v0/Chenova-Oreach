// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/control_media.rs"]
mod control;
#[path = "../../../tests/media/manager/support.rs"]
mod media_support;
use control::*;
use oreach_core::media::{HostHooks, MediaAdapters};
use oreach_media_api::*;
use serde_json::json;
use std::{
    sync::{atomic::Ordering, Arc},
    time::Duration,
};

#[test]
#[ignore = "仅由GitHub真实HTTPS双Engine入口执行"]
fn media_grant_offer_unique_readers_stream_datagram_close_and_manager_cleanup() {
    let pair = Pair::new("media65offer");
    let diagnostic = pair.route("diagnostic_echo");
    assert_eq!(call(&pair.client,"connect",json!({"route_id":diagnostic,"target_device_id":pair.target,"requested_grant":"media_session","user_confirmed":true})).unwrap_err().code,"permission_denied");
    let selected = pair.route("media_session");
    assert_eq!(call(&pair.client,"connect",json!({"route_id":selected,"target_device_id":pair.target,"requested_grant":"media_session"})).unwrap_err().code,"permission_denied");
    let connecting = pair.connect(&selected, "media_session");
    let pending = pair.pending();
    // 旧批准默认诊断，不能根据远端媒体字段自动替用户确认。
    for grant in [None, Some("diagnostic_echo")] {
        assert_eq!(
            call(
                &pair.host,
                "control_plane",
                pair.approval(&pending, grant, 66)
            )
            .unwrap_err()
            .code,
            "permission_denied"
        );
    }
    let mut wrong_revision = pair.approval(&pending, Some("media_session"), 67);
    wrong_revision["expected_revision"] = json!(0);
    assert_eq!(
        call(&pair.host, "control_plane", wrong_revision)
            .unwrap_err()
            .code,
        "state_conflict"
    );
    let mut wrong_peer = pair.approval(&pending, Some("media_session"), 68);
    wrong_peer["expected_peer_public_key"] =
        call(&pair.host, "info", json!({})).unwrap()["public_key"].clone();
    assert_eq!(
        call(&pair.host, "control_plane", wrong_peer)
            .unwrap_err()
            .code,
        "identity_changed"
    );
    let approval = pair.approval(&pending, Some("media_session"), 69);
    cp(&pair.host, approval.clone());
    cp(&pair.host, approval);
    let client = connecting.join().unwrap().unwrap();
    media_support::wait(|| {
        call(&pair.host, "status", json!({})).unwrap()["status"] == "media_authorized"
    });
    let host = call(&pair.host, "status", json!({})).unwrap();
    assert_eq!(client["status"], "media_authorized");
    assert_eq!(client["media_ready"], false);
    assert_eq!(client["session_id"], host["session_id"]);
    for engine in [&*pair.client, &*pair.host] {
        assert_eq!(
            engine.authenticated_session().unwrap().grant(),
            "media_session"
        );
        assert_eq!(
            call(engine, "probe", json!({"message":"禁止媒体读者升级诊断"}))
                .unwrap_err()
                .code,
            "permission_denied"
        );
    }
    let mut c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let mut h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    assert!(pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .is_err());
    assert!(h.session.take_acceptor().is_err());
    assert!(h.session.take_datagrams().is_err());
    let mut host_incoming = h
        .incoming
        .take(
            Duration::from_secs(2),
            &TransportCancel(h.session.cancel_handle()),
        )
        .unwrap();
    let route = Arc::new(media_support::Route::default());
    pair.host_manager
        .configure(MediaAdapters {
            host: Some(Arc::new(media_support::ReadyHost)),
            route: Some(route.clone()),
            route_kinds: vec![RouteKind::Quic],
            host_base_port: Some(47989),
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(|_, r| r.validate()),
                pairing_completed: Arc::new(|_, _| Box::pin(async { Ok(()) })),
            })),
            ..Default::default()
        })
        .unwrap();
    let accepted:OperationAccepted=serde_json::from_value(call(&pair.host,"media.host.prepare",json!({"schema_version":1,"session_id":client["session_id"],"generation":1,"options":{"display_id":"test","capture_id":null,"audio":"muted","allow_input":true}})).unwrap()).unwrap();
    media_support::wait(|| pair.client_manager.received_offer().is_ok());
    let offer = pair.client_manager.received_offer().unwrap();
    offer.validate_for(c.lease.descriptor()).unwrap();
    assert_eq!(offer.session_id, pending["session_id"].as_str().unwrap());
    // offer经过真实控制帧；后续业务流仍由已分离的唯一acceptor取得。
    let mut client_incoming = c
        .incoming
        .take(
            Duration::from_secs(2),
            &TransportCancel(c.session.cancel_handle()),
        )
        .unwrap();
    let mut send = c.session.open_bi(Duration::from_secs(2)).unwrap();
    send.write(b"media65-stream").unwrap();
    send.finish().unwrap();
    let mut receive = host_incoming.accept_bi(Duration::from_secs(2)).unwrap();
    assert_eq!(
        read_exact(&mut receive, b"media65-stream".len()),
        b"media65-stream"
    );
    assert!(receive.read(Duration::from_secs(2)).unwrap().is_none());
    receive.write(b"reverse-after-fin").unwrap();
    assert_eq!(
        read_exact(&mut send, b"reverse-after-fin".len()),
        b"reverse-after-fin"
    );
    let mut host_send = h.session.open_bi(Duration::from_secs(2)).unwrap();
    host_send.write(b"host-stream").unwrap();
    let mut client_receive = client_incoming.accept_bi(Duration::from_secs(2)).unwrap();
    assert_eq!(
        read_exact(&mut client_receive, b"host-stream".len()),
        b"host-stream"
    );
    c.session.send_datagram(b"c-to-h").unwrap();
    assert_eq!(
        h.datagrams.read_datagram(Duration::from_secs(2)).unwrap(),
        b"c-to-h"
    );
    h.session.send_datagram(b"h-to-c").unwrap();
    assert_eq!(
        c.datagrams.read_datagram(Duration::from_secs(2)).unwrap(),
        b"h-to-c"
    );
    cp(
        &pair.client,
        json!({"op":"close","profile_id":"media65","session_id":client["session_id"],"reason":"user_cancelled"}),
    );
    revoked(&[&c.lease, &h.lease]);
    assert!(c.session.cancel_handle().is_cancelled());
    media_support::wait(|| {
        media_support::snapshot(&pair.host_manager, &accepted).phase == MediaPhase::Closed
    });
    assert_eq!(route.closes.load(Ordering::SeqCst), 1);
    assert!(pair.client_manager.received_offer().is_err());
    // 已消费的批准和旧route不能恢复旧媒体租约。
    assert!(call(
        &pair.host,
        "control_plane",
        pair.approval(&pending, Some("media_session"), 69)
    )
    .is_err());
    pair.shutdown();
}

#[test]
#[ignore = "仅由GitHub真实HTTPS双Engine入口执行"]
fn media_rejection_diagnostic_approval_cannot_upgrade_and_device_revoke() {
    let pair = Pair::new("media65revoke");
    let connecting = pair.connect(&pair.route("diagnostic_echo"), "diagnostic_echo");
    let pending = pair.pending();
    assert_eq!(
        call(
            &pair.host,
            "control_plane",
            pair.approval(&pending, Some("media_session"), 70)
        )
        .unwrap_err()
        .code,
        "permission_denied"
    );
    cp(
        &pair.host,
        json!({"op":"reject","profile_id":"media65","session_id":pending["session_id"],"expected_revision":pending["revision"],"idempotency_key":"71".repeat(16)}),
    );
    assert_eq!(
        connecting.join().unwrap().unwrap_err().code,
        "authorization_denied"
    );
    let connecting = pair.connect(&pair.route("media_session"), "media_session");
    let pending = pair.pending();
    cp(
        &pair.host,
        json!({"op":"reject","profile_id":"media65","session_id":pending["session_id"],"expected_revision":pending["revision"],"idempotency_key":"72".repeat(16)}),
    );
    assert_eq!(
        connecting.join().unwrap().unwrap_err().code,
        "authorization_denied"
    );
    let (host, client) = pair.establish();
    let c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    cp(
        &pair.client,
        json!({"op":"revoke","profile_id":"media65","device_id":pair.target}),
    );
    revoked(&[&c.lease, &h.lease]);
    assert!(pair.client.authenticated_session().is_err());
    pair.shutdown();
}

#[test]
#[ignore = "仅由GitHub真实HTTPS双Engine入口执行"]
fn media_profile_logout_revokes_retained_transport() {
    let pair = Pair::new("media65logout");
    let (host, client) = pair.establish();
    let c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    cp(&pair.client, json!({"op":"logout","profile_id":"media65"}));
    assert!(c.lease.validate().is_err());
    revoked(&[&h.lease]);
    pair.shutdown();
}

#[test]
#[ignore = "仅由GitHub真实HTTPS双Engine入口执行，控制面失联后等待真实期限"]
fn media_authorization_expires_when_control_plane_is_unreachable() {
    let pair = Pair::new("media65expiry");
    let (host, client) = pair.establish();
    let c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    let expiry = client["expires_at"].as_u64().unwrap();
    let now = ornova::invite::unix_time().unwrap();
    assert!(expiry > now && expiry <= now + 120);
    let reference = pair.client.authenticated_session().unwrap();
    let fault = Fault::set(json!({"mode":"outage"}));
    let deadline = std::time::Instant::now() + Duration::from_secs(125);
    while c.lease.validate().is_ok() || h.lease.validate().is_ok() {
        assert!(
            std::time::Instant::now() < deadline,
            "失联后超过最后确认期限仍有效"
        );
        std::thread::sleep(Duration::from_millis(50));
    }
    // 对端先到期时QUIC关闭会先使本端租约失效；本端引用由监视线程随后撤销，须在有界窗口内确认。
    wait_for(Duration::from_secs(2), || reference.validate().is_err());
    wait_for(Duration::from_secs(2), || {
        c.session.cancel_handle().is_cancelled()
    });
    assert!(c.session.send_datagram(b"expired").is_err());
    drop(fault);
    std::thread::sleep(Duration::from_secs(2));
    assert!(reference.validate().is_err());
    assert!(pair.client.authenticated_session().is_err());
    pair.shutdown();
}

struct TransportCancel(ornova::CancelHandle);
impl Cancellation for TransportCancel {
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
