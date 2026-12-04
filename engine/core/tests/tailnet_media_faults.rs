// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/tailnet_media_raw.rs"]
mod raw;
#[path = "support/tailnet_media.rs"]
mod support;
use raw::Raw;
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use support::*;
fn connect(pair: &Pair) -> Raw {
    let peer = pair
        .client
        .tailscale_peer(&pair.client_peer)
        .unwrap()
        .snapshot()
        .unwrap();
    Raw {
        socket: peer
            .node
            .dial("tcp", &pair.client_peer, None, pair.port, 3000, None)
            .unwrap(),
        runtime: peer.runtime,
    }
}
fn request_message(id: &str) -> Value {
    json!({"kind":"request","schema_version":1,"session_id":id,"client_epoch":"cloud-raw-peer","requested_grant":"media_session"})
}
fn raw_approved(
    pair: &Pair,
    id: &str,
) -> (Raw, Value, oreach_core::tailnet_media::TailnetMediaOwner) {
    let socket = connect(pair);
    socket.send(request_message(id));
    let pending = socket.receive();
    assert_eq!(pending["kind"], "pending");
    let view = pair.pending(id);
    pair.accept(&view);
    let accepted = socket.receive();
    assert_eq!(accepted["kind"], "accept");
    assert_eq!(accepted["context"], pending["context"]);
    socket.send(json!({"kind":"confirm","context":pending["context"]}));
    assert_eq!(socket.receive()["kind"], "ready");
    wait(Duration::from_secs(5), || {
        (Pair::state(&pair.host, id)["status"] == "media_authorized").then_some(())
    });
    let owner = pair
        .host
        .take_tailnet_media(view["route_id"].as_str().unwrap())
        .unwrap();
    (socket, pending["context"].clone(), owner)
}
#[test]
#[ignore = "仅云端真实连接停发保活，等待生产40秒期限"]
fn tailnet_missing_confirmation_and_unacknowledged_lease_expire() {
    let pair = Pair::new();
    let id = "79000000000000000000000000000001";
    let socket = connect(&pair);
    socket.send(request_message(id));
    let _pending = socket.receive();
    let view = pair.pending(id);
    pair.accept(&view);
    assert_eq!(socket.receive()["kind"], "accept");
    assert!(pair
        .host
        .take_tailnet_media(view["route_id"].as_str().unwrap())
        .is_err());
    wait(Duration::from_secs(8), || {
        (Pair::state(&pair.host, id)["status"] == "media_terminated").then_some(())
    });
    let (raw, context, owner) = raw_approved(&pair, "79000000000000000000000000000002");
    let started = Instant::now();
    let mut sent = 0;
    let mut next = started;
    wait(Duration::from_secs(45), || {
        if let Err(error) = owner.lease().validate() {
            return Some(error);
        }
        // 持续发送合法心跳但从不确认host消息，验证双向确认期限不能被单向流量续租。
        if started.elapsed() < Duration::from_secs(35) && Instant::now() >= next {
            sent += 1;
            raw.send(json!({"tailnet_lease":1,"context":context,"sequence":sent,"acknowledged":0}));
            next = Instant::now() + Duration::from_secs(5);
        }
        None
    });
    assert!(sent >= 5);
    assert_eq!(owner.snapshot()["state"], "expired");
    assert!(owner.binding().is_err());
}
#[test]
#[ignore = "仅云端真实tsnet EOF，区分待批准失效与已接受连接断开"]
fn tailnet_pending_and_accepted_eof_keep_distinct_terminal_states() {
    let pair = Pair::new();
    for (id, accepted, expected, revision, error) in [
        (
            "79000000000000000000000000000004",
            false,
            "expired",
            2,
            "authorization_expired",
        ),
        (
            "79000000000000000000000000000005",
            true,
            "closed",
            3,
            "transport_closed",
        ),
    ] {
        let socket = connect(&pair);
        socket.send(request_message(id));
        assert_eq!(socket.receive()["kind"], "pending");
        let pending = pair.pending(id);
        if accepted {
            pair.accept(&pending);
            assert_eq!(socket.receive()["kind"], "accept");
        }
        // 真实半关闭触发Reader::exact的EOF；保持读方向以接收host拒绝帧。
        socket.socket.shutdown_write(2000, None).unwrap();
        let terminal = wait(Duration::from_secs(5), || {
            let view = Pair::state(&pair.host, id);
            (view["status"] == "media_terminated").then_some(view)
        });
        assert_eq!(terminal["state"], expected);
        assert_eq!(terminal["error"], error);
        assert_eq!(terminal["revision"], revision);
        assert!(pair
            .host
            .take_tailnet_media(pending["route_id"].as_str().unwrap())
            .is_err());
        let after = Pair::state(&pair.host, id);
        assert_eq!(after["state"], expected);
        assert_eq!(after["error"], error);
        assert_eq!(after["revision"], revision);
        println!("tailnet_eof_terminal_evidence={after}");
    }
}

#[test]
#[ignore = "仅云端实际源身份、重复会话与非法offer"]
fn tailnet_wire_replay_spoofing_and_wrong_offer_are_rejected() {
    let pair = Pair::new();
    let id = "79000000000000000000000000000003";
    let socket = connect(&pair);
    let mut spoofed = request_message(id);
    spoofed["peer_id"] = json!("forged-identity");
    socket.send(spoofed);
    assert_eq!(socket.receive()["kind"], "reject");
    assert!(
        request(&pair.host, "tailnet_media", json!({"op":"sessions"}))["sessions"]
            .as_array()
            .unwrap()
            .is_empty()
    );
    let (raw, context, owner) = raw_approved(&pair, id);
    assert_eq!(owner.binding().unwrap().peer_id, pair.host_peer);
    // 真实host授权不允许peer发送host offer；同时带错误session/generation。
    let examples: Value =
        serde_json::from_str(include_str!("../../media-api/schema/examples.json")).unwrap();
    let mut offer = examples
        .as_array()
        .unwrap()
        .iter()
        .find(|x| x["type"] == "MediaOffer")
        .map(|x| x["value"].clone())
        .unwrap_or_else(|| {
            examples
                .as_array()
                .unwrap()
                .iter()
                .find(|x| x["name"] == "route-open")
                .unwrap()["value"]["offer"]
                .clone()
        });
    offer["session_id"] = json!("stale");
    offer["generation"] = json!(2);
    raw.send(offer);
    wait(Duration::from_secs(5), || owner.lease().validate().err());
    let duplicate = connect(&pair);
    duplicate.send(request_message(id));
    assert_eq!(duplicate.receive()["code"], "duplicate_request");
    assert_eq!(context["session_id"], id);
}
#[test]
#[ignore = "仅云端官方testcontrol真实netmap peer移除"]
fn tailnet_netmap_peer_removal_revokes_without_waiting_for_heartbeat() {
    let pair = Pair::new();
    let (host, client) = pair.approved();
    host.validate().unwrap();
    client.validate().unwrap();
    assert_eq!(
        host.snapshot()["peer_id"].as_str(),
        Some(pair.host_peer.as_str())
    );
    assert_eq!(
        client.snapshot()["peer_id"].as_str(),
        Some(pair.client_peer.as_str())
    );
    let started = Instant::now();
    remove_peer(&pair.host, &pair.client_peer, &pair.host_peer);
    wait_revoked(&host, Duration::from_secs(2));
    assert!(started.elapsed() < Duration::from_secs(8));
    let host_snapshot = host.snapshot();
    assert_eq!(
        host_snapshot["error"], "identity_changed",
        "host lease必须由真实netmap身份变化撤销，不能由心跳超时替代"
    );
    println!("fault88 host_revocation_error={}", host_snapshot["error"]);
    // 单边删除WireGuard peer后，FIN不能再保证送达另一端；另一端的netmap仍需控制服务更新。
    let started = Instant::now();
    remove_peer(&pair.client, &pair.host_peer, &pair.client_peer);
    wait_revoked(&client, Duration::from_secs(2));
    assert!(started.elapsed() < Duration::from_secs(5));
    let client_snapshot = client.snapshot();
    assert_eq!(
        client_snapshot["error"], "identity_changed",
        "client lease必须由真实netmap身份变化撤销，不能由心跳超时替代"
    );
    println!(
        "fault88 both_netmaps_removed host={} client={}",
        host.snapshot()["state"],
        client.snapshot()["state"]
    );
}

#[test]
#[ignore = "仅云端单边真实peer移除，未获netmap更新的一端受生产保活期限约束"]
fn tailnet_one_sided_peer_removal_keeps_remote_lease_bounded() {
    let pair = Pair::new();
    let (host, client) = pair.approved();
    assert_eq!(
        host.snapshot()["peer_id"].as_str(),
        Some(pair.host_peer.as_str())
    );
    remove_peer(&pair.host, &pair.client_peer, &pair.host_peer);
    wait_revoked(&host, Duration::from_secs(2));
    let snapshot = request(&pair.client, "tailscale", json!({"op":"snapshot"}));
    assert!(snapshot["peers"]
        .as_array()
        .unwrap()
        .iter()
        .any(|p| p["id"] == pair.client_peer));
    // 对端没有收到PeersRemoved，真实传输错误或原有40秒双向保活负责结束批准。
    wait_revoked(&client, Duration::from_secs(45));
}
