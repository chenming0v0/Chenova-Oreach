// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/control_media.rs"]
mod control;
#[path = "../../../tests/media/manager/support.rs"]
mod media_support;
use control::*;
use oreach_media_api::Cancellation;
use serde_json::json;
use std::time::{Duration, Instant};

#[test]
#[ignore = "GitHub双HTTPS/双Engine真实跨120秒；含已提交PUT丢响应及后端撤销"]
fn media_both_renew_beyond_initial_window_then_backend_revokes() {
    let pair = Pair::new("media72rolling");
    let (host, client) = pair.establish();
    let id = client["session_id"].as_str().unwrap();
    let initial = current(&pair.client, id);
    let reference = pair.client.authenticated_session().unwrap();
    let host_reference = pair.host.authenticated_session().unwrap();
    let initial_expiry = reference.expires_at().unwrap();
    let mut c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let mut h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    let client_device = call(&pair.client, "info", json!({})).unwrap()["device_id"].clone();
    let fault =
        Fault::set(json!({"mode":"lost_response","session_id":id,"device_id":client_device}));
    let started = Instant::now();
    // 真实等待超过批准时刻+120；每2秒验证同一媒体租约和双向DATAGRAM。
    while started.elapsed() < Duration::from_secs(130) {
        datagrams(&mut c, &mut h);
        std::thread::sleep(Duration::from_secs(2));
    }
    assert!(reference.expires_at().unwrap() > initial_expiry);
    assert!(host_reference.expires_at().unwrap() > initial_expiry);
    c.lease.validate().unwrap();
    h.lease.validate().unwrap();
    let latest = current(&pair.client, id);
    assert_eq!(
        latest["coordination_expires_at"],
        initial["coordination_expires_at"]
    );
    assert_eq!(
        latest["media_lease"]["max_expires_at"],
        initial["media_lease"]["max_expires_at"]
    );
    assert!(
        events().iter().any(|v| v["method"] == "GET"
            && v["path"] == format!("/v0/sessions/{id}")
            && v["expires_at"].as_u64().is_some_and(|t| t > initial_expiry)
            && v["coordination_expires_at"] == initial["coordination_expires_at"]
            && v["admission_present"] == false
            && v["candidates_present"] == false),
        "原协调窗口结束后必须取得不再携带准入或候选的真实HTTP快照"
    );
    for role in ["initiator_generation", "target_generation"] {
        assert!(latest["media_lease"][role].as_u64().unwrap() >= 3);
    }
    let renewals: Vec<_> = events()
        .into_iter()
        .filter(|v| {
            v["method"] == "PUT"
                && v["device_id"] == client_device
                && v["path"] == format!("/v0/sessions/{id}/lease")
                && v["generation"] == 1
                && v["status"] == 200
        })
        .collect();
    assert!(renewals.len() >= 2, "已提交的超时请求未按同代重试");
    assert_eq!(
        renewals[0]["media_lease"]["initiator_expires_at"],
        renewals[1]["media_lease"]["initiator_expires_at"]
    );
    // 真实双向流在原协调窗口结束后仍使用同一认证连接。
    let mut incoming = h
        .incoming
        .take(
            Duration::from_secs(2),
            &TransportCancel(h.session.cancel_handle()),
        )
        .unwrap();
    let mut outgoing = c.session.open_bi(Duration::from_secs(2)).unwrap();
    outgoing.write(b"after-initial-expiry").unwrap();
    outgoing.finish().unwrap();
    let mut received = incoming.accept_bi(Duration::from_secs(2)).unwrap();
    assert_eq!(read_exact(&mut received, 20), b"after-initial-expiry");
    received.write(b"still-authorized").unwrap();
    assert_eq!(read_exact(&mut outgoing, 16), b"still-authorized");
    drop(fault);
    let fault = Fault::set(json!({"mode":"revoke","session_id":id}));
    wait_for(Duration::from_secs(35), || {
        current(&pair.client, id)["state"] == "closed"
    });
    let terminal = current(&pair.client, id);
    assert_eq!(terminal["state"], "closed");
    wait_for(Duration::from_secs(35), || {
        c.lease.validate().is_err() && h.lease.validate().is_err()
    });
    assert!(reference.validate().is_err() && host_reference.validate().is_err());
    wait_for(Duration::from_secs(2), || {
        c.session.cancel_handle().is_cancelled()
    });
    assert!(c.session.send_datagram(b"revoked").is_err());
    drop(fault);
    wait_for(Duration::from_secs(35), || {
        current(&pair.host, id)["state"] == "closed"
    });
    pair.shutdown();
}

#[test]
#[ignore = "GitHub真实HTTP只阻断target续租；initiator仍正常续租"]
fn media_one_side_cannot_renew_for_the_other() {
    let pair = Pair::new("media72oneside");
    let (host, client) = pair.establish();
    let id = client["session_id"].as_str().unwrap();
    let initial = current(&pair.client, id);
    let reference = pair.client.authenticated_session().unwrap();
    let mut c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let mut h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    let fault = Fault::set(json!({"mode":"one_side","device_id":pair.target,"session_id":id}));
    let started = Instant::now();
    while started.elapsed() < Duration::from_secs(65) {
        datagrams(&mut c, &mut h);
        std::thread::sleep(Duration::from_secs(2));
    }
    let one = current(&pair.client, id);
    assert!(one["media_lease"]["initiator_generation"].as_u64().unwrap() >= 2);
    assert_eq!(one["media_lease"]["target_generation"], 0);
    assert_eq!(one["expires_at"], initial["expires_at"]);
    assert_eq!(
        reference.expires_at().unwrap(),
        initial["expires_at"].as_u64().unwrap()
    );
    let keep_until = initial["expires_at"].as_u64().unwrap().saturating_sub(8);
    while ornova::invite::unix_time().unwrap() < keep_until {
        datagrams(&mut c, &mut h);
        std::thread::sleep(Duration::from_secs(1));
    }
    wait_for(Duration::from_secs(12), || {
        c.lease.validate().is_err() && h.lease.validate().is_err()
    });
    // 对端先到期时QUIC关闭会先使本端租约失效；本端引用由监视线程随后撤销，须在有界窗口内确认。
    wait_for(Duration::from_secs(2), || reference.validate().is_err());
    wait_for(Duration::from_secs(2), || {
        c.session.cancel_handle().is_cancelled()
    });
    assert!(c.session.send_datagram(b"expired").is_err());
    drop(fault);
    wait_for(Duration::from_secs(15), || {
        matches!(
            current(&pair.client, id)["state"].as_str(),
            Some("closed" | "expired")
        ) && matches!(
            current(&pair.host, id)["state"].as_str(),
            Some("closed" | "expired")
        )
    });
    pair.shutdown();
}

#[test]
#[ignore = "GitHub真实诊断等待固定120秒；不得媒体续租或升级"]
fn diagnostic_stays_fixed_and_never_sends_media_lease() {
    let pair = Pair::new("media72diagnostic");
    let joining = pair.connect(&pair.route("diagnostic_echo"), "diagnostic_echo");
    let pending = pair.pending();
    cp(
        &pair.host,
        pair.approval(&pending, Some("diagnostic_echo"), 73),
    );
    let connected = joining.join().unwrap().unwrap();
    let id = connected["session_id"].as_str().unwrap();
    let reference = pair.client.authenticated_session().unwrap();
    let initial = reference.expires_at().unwrap();
    assert_eq!(reference.grant(), "diagnostic_echo");
    assert!(pair
        .client
        .take_media_transport(reference.route_id())
        .is_err());
    let started = Instant::now();
    while started.elapsed() < Duration::from_secs(65) {
        call(&pair.client, "probe", json!({"message":"diagnostic72"})).unwrap();
        assert_eq!(reference.expires_at().unwrap(), initial);
        std::thread::sleep(Duration::from_secs(4));
    }
    assert!(current(&pair.client, id).get("media_lease").is_none());
    wait_for(Duration::from_secs(65), || reference.validate().is_err());
    assert!(!events()
        .iter()
        .any(|v| v["method"] == "PUT" && v["path"] == format!("/v0/sessions/{id}/lease")));
    pair.shutdown();
}

#[test]
#[ignore = "GitHub真实媒体主动停止先本地撤销再DELETE；保留引用不得恢复"]
fn media_stop_revokes_locally_and_deletes_backend_lease() {
    let pair = Pair::new("media72stop");
    let (host, client) = pair.establish();
    let id = client["session_id"].as_str().unwrap();
    let reference = pair.client.authenticated_session().unwrap();
    let c = pair
        .client
        .take_media_transport(client["route_id"].as_str().unwrap())
        .unwrap();
    let h = pair
        .host
        .take_media_transport(host["route_id"].as_str().unwrap())
        .unwrap();
    pair.client_manager.revoke_session(id);
    assert!(c.lease.validate().is_err());
    wait_for(Duration::from_secs(2), || reference.validate().is_err());
    wait_for(Duration::from_secs(15), || {
        events().iter().any(|v| {
            v["method"] == "DELETE"
                && v["status"] == 200
                && v["path"] == format!("/v0/sessions/{id}/lease")
        })
    });
    wait_for(Duration::from_secs(35), || {
        current(&pair.host, id)["state"] == "closed"
    });
    revoked(&[&h.lease]);
    let count = events()
        .iter()
        .filter(|v| v["method"] == "PUT" && v["path"] == format!("/v0/sessions/{id}/lease"))
        .count();
    std::thread::sleep(Duration::from_secs(32));
    assert_eq!(
        events()
            .iter()
            .filter(|v| v["method"] == "PUT" && v["path"] == format!("/v0/sessions/{id}/lease"))
            .count(),
        count
    );
    assert!(reference.validate().is_err());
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
