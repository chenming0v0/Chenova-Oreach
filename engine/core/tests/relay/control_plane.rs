// SPDX-License-Identifier: AGPL-3.0-only
#[path = "../support/control_media.rs"]
mod control;
#[path = "../../../../tests/media/manager/support.rs"]
mod media_support;
use control::*;
use serde_json::{json, Value};
use std::{thread, time::Duration};
fn establish(pair: &Pair) -> (Value, Value) {
    let routes = call(&pair.client, "routes", json!({"target_device_id":pair.target,"requested_grant":"media_session","sources":[source()]})).unwrap();
    let route = routes["routes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["path"] == "relay-quic" && r["available"] == true)
        .expect("真实Onexus需支持任务87合同");
    let client = pair.client.clone();
    let request = json!({"route_id":route["route_id"],"target_device_id":pair.target,"requested_grant":"media_session","user_confirmed":true});
    let pending_client = thread::spawn(move || call(&client, "connect", request));
    let pending = pair.pending();
    let mut approval = pair.approval(&pending, Some("media_session"), 87);
    approval["relay"] = true.into();
    cp(&pair.host, approval);
    let client = pending_client.join().unwrap().unwrap();
    wait_for(Duration::from_secs(10), || {
        call(&pair.host, "status", json!({})).unwrap()["status"] == "media_authorized"
    });
    let host = call(&pair.host, "status", json!({})).unwrap();
    for dto in [&host, &client] {
        assert_eq!(dto["path"], "relay-quic");
        assert_eq!(dto["relay"], true);
        assert_eq!(dto["source"], "self_hosted");
        assert_eq!(dto["rtt_source"], "quic");
        assert!(dto["rtt_ms"].as_f64().unwrap() > 0.0);
        let text = dto.to_string();
        for secret in [
            "password",
            "username",
            "credential_expires_at",
            "admission_secret",
        ] {
            assert!(!text.contains(secret));
        }
    }
    (host, client)
}
#[test]
fn relay_approved_media_1400_rolls_past_candidate_window_then_revokes() {
    let pair = Pair::new("relay87rolling");
    let (h, c) = establish(&pair);
    let id = c["session_id"].as_str().unwrap();
    let initial = current(&pair.client, id);
    let reference = pair.client.authenticated_session().unwrap();
    let mut ct = pair
        .client
        .take_media_transport(c["route_id"].as_str().unwrap())
        .unwrap();
    let mut ht = pair
        .host
        .take_media_transport(h["route_id"].as_str().unwrap())
        .unwrap();
    wait_for(Duration::from_secs(8), || {
        ct.session.max_datagram_size().unwrap() >= 1410
            && ht.session.max_datagram_size().unwrap() >= 1410
    });
    let start = std::time::Instant::now();
    let mut sent = 0u64;
    let mut delivered = 0u64;
    let mut missed_streak = 0u64;
    let mut last_delivery = std::time::Instant::now();
    // QUIC DATAGRAM 本身不保证送达；权限刷新窗口允许个别丢失，但必须持续有数据且送达率≥95%。
    while start.elapsed() < Duration::from_secs(130) {
        for (direction, sender, receiver) in [
            ("client->host", &ct.session, &mut ht.datagrams),
            ("host->client", &ht.session, &mut ct.datagrams),
        ] {
            sender.send_datagram(&[87; 1410]).unwrap();
            sent += 1;
            match receiver.read_datagram(Duration::from_secs(3)) {
                Ok(payload) => {
                    assert_eq!(payload, [87; 1410]);
                    delivered += 1;
                    missed_streak = 0;
                    last_delivery = std::time::Instant::now();
                }
                Err(error) => {
                    missed_streak += 1;
                    eprintln!(
                        "中继丢失 {direction} 第 {missed_streak} 个数据报，已送达 {delivered}/{sent}，{:?}：{error:?}",
                        start.elapsed()
                    );
                    if missed_streak >= 5 {
                        panic!(
                            "中继数据在 {:?} 时连续丢失（{direction}）；closed={} cancelled={} 会话={} 客户端={:?} 主机={:?}",
                            start.elapsed(),
                            ct.session.is_closed(),
                            ct.session.cancel_handle().is_cancelled(),
                            current(&pair.client, id),
                            call(&pair.client, "status", json!({})),
                            call(&pair.host, "status", json!({})),
                        );
                    }
                }
            }
        }
        if start.elapsed().as_secs() % 20 < 3 {
            eprintln!(
                "中继滚动 {:?}，revision={}，送达={delivered}/{sent}",
                start.elapsed(),
                current(&pair.client, id)["revision"]
            );
        }
        thread::sleep(Duration::from_secs(2));
    }
    assert!(
        delivered * 100 >= sent * 95,
        "中继送达率低于95%：{delivered}/{sent}"
    );
    assert!(
        last_delivery.elapsed() < Duration::from_secs(8),
        "中继末尾八秒无数据送达"
    );
    let latest = current(&pair.client, id);
    assert_eq!(
        initial["coordination_expires_at"],
        latest["coordination_expires_at"]
    );
    assert!(reference.expires_at().unwrap() > initial["expires_at"].as_u64().unwrap());
    let fault = Fault::set(json!({"mode":"revoke","session_id":id}));
    wait_for(Duration::from_secs(40), || {
        reference.validate().is_err() && ct.session.cancel_handle().is_cancelled()
    });
    assert!(ct.session.send_datagram(b"revoked").is_err());
    drop(fault);
    pair.shutdown();
}
#[test]
fn relay_logout_closes_retained_media_and_releases_credentials() {
    let pair = Pair::new("relay87logout");
    let (h, c) = establish(&pair);
    let id = c["session_id"].as_str().unwrap();
    let ct = pair
        .client
        .take_media_transport(c["route_id"].as_str().unwrap())
        .unwrap();
    let ht = pair
        .host
        .take_media_transport(h["route_id"].as_str().unwrap())
        .unwrap();
    cp(&pair.client, json!({"op":"logout","profile_id":"media65"}));
    wait_for(Duration::from_secs(2), || {
        ct.session.cancel_handle().is_cancelled()
    });
    assert!(ct.lease.validate().is_err());
    assert!(ct.session.send_datagram(b"after-logout").is_err());
    wait_for(Duration::from_secs(15), || {
        events()
            .iter()
            .any(|e| e["method"] == "DELETE" && e["path"] == format!("/v0/sessions/{id}/relay"))
    });
    drop((ct, ht));
    pair.shutdown();
}
#[test]
fn relay_one_side_renewal_cannot_extend_other_media_lease() {
    let pair = Pair::new("relay87oneside");
    let (h, c) = establish(&pair);
    let id = c["session_id"].as_str().unwrap();
    let initial = current(&pair.client, id);
    let reference = pair.client.authenticated_session().unwrap();
    let ct = pair
        .client
        .take_media_transport(c["route_id"].as_str().unwrap())
        .unwrap();
    let ht = pair
        .host
        .take_media_transport(h["route_id"].as_str().unwrap())
        .unwrap();
    let fault = Fault::set(json!({"mode":"one_side","session_id":id,"device_id":pair.target}));
    wait_for(Duration::from_secs(135), || {
        ct.session.cancel_handle().is_cancelled() && ht.session.cancel_handle().is_cancelled()
    });
    assert!(reference.validate().is_err());
    assert!(ct.session.send_datagram(b"expired").is_err());
    assert!(events().iter().any(|e| {
        e["expires_at"] == initial["expires_at"]
            && e["media_lease"]["initiator_generation"]
                .as_u64()
                .is_some_and(|g| g >= 1)
            && e["media_lease"]["target_generation"] == 0
    }));
    drop(fault);
    pair.shutdown();
}
