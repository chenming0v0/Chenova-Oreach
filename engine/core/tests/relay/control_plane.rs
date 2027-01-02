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
fn relay_approved_media_1400_bidirectional_then_revokes() {
    let pair = Pair::new("relay87rolling");
    let (h, c) = establish(&pair);
    let id = c["session_id"].as_str().unwrap();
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
    // 保留双向媒体边界和送达率断言，按包数结束。
    let mut sent = 0u64;
    let mut delivered = 0u64;
    for _ in 0..20 {
        for (sender, receiver) in [
            (&ct.session, &mut ht.datagrams),
            (&ht.session, &mut ct.datagrams),
        ] {
            sender.send_datagram(&[87; 1410]).unwrap();
            sent += 1;
            if let Ok(payload) = receiver.read_datagram(Duration::from_secs(3)) {
                assert_eq!(payload, [87; 1410]);
                delivered += 1;
            }
        }
    }
    assert!(
        delivered * 100 >= sent * 95,
        "中继送达率低于95%：{delivered}/{sent}"
    );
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
fn routes_emit_direct_before_relay_when_relay_enabled() {
    let pair = Pair::new("relay87order");
    let routes = call(
        &pair.client,
        "routes",
        json!({
            "target_device_id": pair.target,
            "requested_grant": "media_session",
            "sources": [source()]
        }),
    )
    .unwrap();
    let list = routes["routes"].as_array().unwrap();
    let direct_idx = list
        .iter()
        .position(|r| r["path"] == "direct-quic" && r["available"] == true)
        .expect("应返回可用 direct-quic 线路");
    let relay_idx = list
        .iter()
        .position(|r| r["path"] == "relay-quic" && r["available"] == true)
        .expect("开启 relay 时应返回可用 relay-quic 线路");
    assert!(
        direct_idx < relay_idx,
        "direct-quic 应排在 relay-quic 之前作为默认线路"
    );
    pair.shutdown();
}

#[test]
fn join_same_account_host_auto_switches_to_relay_for_relay_only_peer() {
    let pair = Pair::new("relay87auto_host");
    let routes = call(
        &pair.client,
        "routes",
        json!({
            "target_device_id": pair.target,
            "requested_grant": "media_session",
            "sources": [source()]
        }),
    )
    .unwrap();
    let route = routes["routes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["path"] == "relay-quic" && r["available"] == true)
        .expect("真实Onexus需支持任务87合同");
    let client = pair.client.clone();
    let request = json!({
        "route_id": route["route_id"],
        "target_device_id": pair.target,
        "requested_grant": "media_session",
        "user_confirmed": true
    });
    let pending_client = thread::spawn(move || call(&client, "connect", request));
    let pending = pair.pending();
    // 故意不设置 approval["relay"] = true，模拟 JoinSameAccount 默认 relay: false。
    let approval = pair.approval(&pending, Some("media_session"), 87);
    cp(&pair.host, approval);
    let client = pending_client.join().unwrap().unwrap();
    wait_for(Duration::from_secs(10), || {
        call(&pair.host, "status", json!({})).unwrap()["status"] == "media_authorized"
    });
    let host = call(&pair.host, "status", json!({})).unwrap();
    for dto in [&host, &client] {
        assert_eq!(dto["path"], "relay-quic");
        assert_eq!(dto["relay"], true);
    }
    pair.shutdown();
}
