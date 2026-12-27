// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/control_media.rs"]
mod control;
#[path = "../../../tests/media/manager/support.rs"]
mod media_support;
use control::*;
use oreach_media_api::Cancellation;
use serde_json::json;
use std::time::Duration;

#[test]
#[ignore = "GitHub 双 HTTPS 与双引擎，覆盖续租响应丢失、同代重试与撤销"]
fn media_both_renew_then_backend_revokes() {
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
    // 双方首次确认续租后立即检查重试和撤销。
    wait_for(Duration::from_secs(75), || {
        reference.expires_at().unwrap() > initial_expiry
            && host_reference.expires_at().unwrap() > initial_expiry
    });
    datagrams(&mut c, &mut h);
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
    // 续租后沿用同一条认证连接。
    let mut incoming = h
        .incoming
        .take(
            Duration::from_secs(2),
            &TransportCancel(h.session.cancel_handle()),
        )
        .unwrap();
    let mut outgoing = c.session.open_bi(Duration::from_secs(2)).unwrap();
    outgoing.write(b"after-renewal").unwrap();
    outgoing.finish().unwrap();
    let mut received = incoming.accept_bi(Duration::from_secs(2)).unwrap();
    assert_eq!(read_exact(&mut received, 13), b"after-renewal");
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
