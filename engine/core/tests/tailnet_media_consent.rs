// SPDX-License-Identifier: AGPL-3.0-only
#[path = "support/tailnet_media.rs"]
mod support;
use serde_json::json;
use std::time::{Duration, Instant};
use support::*;

#[test]
#[ignore = "仅GitHub托管云端真实两tsnet节点与testcontrol"]
fn tailnet_explicit_consent_rejection_cancel_and_fresh_retry() {
    let pair = Pair::new();
    let diagnostic = pair.route("diagnostic_echo");
    assert_eq!(diagnostic["grant"], "transport_socket");
    assert!(pair.client.request("connect", &json!({"route_id":diagnostic["route_id"],"target_device_id":pair.client_peer,"requested_grant":"media_session","user_confirmed":true}).to_string()).is_err());
    let route = pair.route("media_session");
    assert!(pair.client.request("connect", &json!({"route_id":route["route_id"],"target_device_id":pair.client_peer,"requested_grant":"media_session"}).to_string()).is_err());
    let (s, p) = pair.begin();
    assert!(pair
        .client
        .take_tailnet_media(s["route_id"].as_str().unwrap())
        .is_err());
    assert_eq!(p["peer_id"], pair.host_peer);
    assert!(p.get("peer_public_key").is_none());
    assert!(p.get("profile_id").is_none());
    let mut approval = json!({"op":"accept","session_id":p["session_id"],"expected_revision":p["revision"],"expected_peer_id":p["peer_id"],"expected_grant":"media_session","user_confirmed":false});
    assert!(pair
        .host
        .request("tailnet_media", &approval.to_string())
        .is_err());
    approval["user_confirmed"] = json!(true);
    approval["expected_peer_id"] = json!("spoofed-peer");
    assert!(pair
        .host
        .request("tailnet_media", &approval.to_string())
        .is_err());
    approval["expected_peer_id"] = p["peer_id"].clone();
    approval["expected_revision"] = json!(99);
    assert!(pair
        .host
        .request("tailnet_media", &approval.to_string())
        .is_err());
    approval["expected_revision"] = p["revision"].clone();
    approval["expected_grant"] = json!("diagnostic_echo");
    assert!(pair
        .host
        .request("tailnet_media", &approval.to_string())
        .is_err());
    request(
        &pair.host,
        "tailnet_media",
        json!({"op":"reject","session_id":p["session_id"],"expected_revision":p["revision"],"expected_peer_id":p["peer_id"]}),
    );
    let old_id = s["session_id"].as_str().unwrap();
    wait(Duration::from_secs(5), || {
        (Pair::state(&pair.client, old_id)["status"] == "media_terminated").then_some(())
    });
    assert_eq!(Pair::state(&pair.client, old_id)["state"], "rejected");
    assert_eq!(
        Pair::state(&pair.client, old_id)["error"],
        "authorization_denied"
    );
    assert!(pair.client.request("connect", &json!({"route_id":s["route_id"],"target_device_id":pair.client_peer,"requested_grant":"media_session","user_confirmed":true}).to_string()).is_err());
    approval["expected_grant"] = json!("media_session");
    assert!(pair
        .host
        .request("tailnet_media", &approval.to_string())
        .is_err());
    let (next, pending) = pair.begin();
    assert_ne!(next["session_id"], s["session_id"]);
    let started = Instant::now();
    request(&pair.client, "disconnect", json!({}));
    assert!(started.elapsed() < Duration::from_secs(2));
    wait(Duration::from_secs(5), || {
        (Pair::state(&pair.host, pending["session_id"].as_str().unwrap())["status"]
            == "media_terminated")
            .then_some(())
    });
    let (host, client) = pair.approved();
    assert_eq!(host.binding().unwrap().peer_id, pair.host_peer);
    assert_eq!(client.binding().unwrap().peer_id, pair.client_peer);
    assert!(pair.client.take_media_transport(client.route_id()).is_err());
    client.cancel();
    assert!(client.lease().validate().is_err());
    wait(Duration::from_secs(5), || host.lease().validate().err());
}

#[test]
#[ignore = "仅云端真实批准超时，不缩短生产60秒窗口"]
fn tailnet_pending_expires_and_never_revives() {
    let pair = Pair::new();
    let (s, p) = pair.begin();
    let id = s["session_id"].as_str().unwrap();
    let expired = Pair::wait_expired_state(&pair.host, &pair.client, id, Duration::from_secs(70));
    assert_eq!(expired["state"], "expired");
    assert!(pair.host.request("tailnet_media", &json!({"op":"accept","session_id":id,"expected_revision":p["revision"],"expected_peer_id":p["peer_id"],"expected_grant":"media_session","user_confirmed":true}).to_string()).is_err());
    assert_eq!(Pair::state(&pair.host, id)["state"], "expired");
    assert!(pair
        .host
        .take_tailnet_media(p["route_id"].as_str().unwrap())
        .is_err());
    assert_eq!(Pair::state(&pair.host, id)["state"], "expired");
}

#[test]
#[ignore = "仅云端真实保活及退出撤销"]
fn tailnet_live_lease_survives_initial_window_and_logout_revokes() {
    let pair = Pair::new();
    let (host, client) = pair.approved();
    let until = Instant::now() + Duration::from_secs(65);
    while Instant::now() < until {
        host.lease().validate().unwrap();
        client.lease().validate().unwrap();
        std::thread::sleep(Duration::from_millis(100));
    }
    let stale_route = pair.route("media_session");
    request(&pair.client, "tailscale", json!({"op":"logout"}));
    assert!(client.lease().validate().is_err());
    wait(Duration::from_secs(5), || host.lease().validate().err());
    assert!(client.binding().is_err());
    let key = zeroize::Zeroizing::new(std::env::var("OREACH_TSNET_TEST_AUTH_KEY").unwrap());
    request(
        &pair.client,
        "tailscale",
        json!({"op":"login_auth_key","auth_key":key.as_str(),"timeout_ms":30000}),
    );
    assert!(client.lease().validate().is_err());
    assert!(pair.client.request("connect", &json!({"route_id":stale_route["route_id"],"target_device_id":pair.client_peer,"requested_grant":"media_session","user_confirmed":true}).to_string()).is_err());
}

#[test]
#[ignore = "仅云端真实Tailnet批准及停止busy重试"]
fn tailnet_stop_busy_retains_owner_until_cleanup_retry() {
    use oreach_core::media::MediaAdapters;
    use oreach_media_api::{MediaError, MediaErrorCode, MediaStage};
    use std::sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Arc,
    };
    let pair = Pair::new();
    let (host, client) = pair.approved();
    let manager = pair.host.media_manager().unwrap();
    let ready = Arc::new(AtomicBool::new(false));
    let calls = Arc::new(AtomicUsize::new(0));
    let ready_hook = ready.clone();
    let calls_hook = calls.clone();
    manager
        .configure(MediaAdapters {
            close_transport: Some(Arc::new(move || {
                let ready = ready_hook.clone();
                let calls = calls_hook.clone();
                Box::pin(async move {
                    calls.fetch_add(1, Ordering::SeqCst);
                    if !ready.load(Ordering::SeqCst) {
                        return Err(MediaError {
                            code: MediaErrorCode::Busy,
                            stage: MediaStage::Stop,
                            detail: "测试传输尚未完成回收".into(),
                            retryable: true,
                            upstream_code: None,
                        });
                    }
                    Ok(())
                })
            })),
            ..Default::default()
        })
        .unwrap();
    let route = host.route_id().to_owned();
    assert_eq!(manager.shutdown().unwrap_err().code, MediaErrorCode::Busy);
    assert!(calls.load(Ordering::SeqCst) >= 1);
    assert_eq!(host.route_id(), route);
    assert!(host.lease().validate().is_err());
    wait(Duration::from_secs(5), || client.lease().validate().err());
    assert!(pair.host.take_tailnet_media(&route).is_err());
    ready.store(true, Ordering::SeqCst);
    wait(Duration::from_secs(5), || manager.shutdown().ok());
    assert!(calls.load(Ordering::SeqCst) >= 2);
    request(&pair.host, "tailnet_media", json!({"op":"stop"}));
    request(&pair.client, "tailnet_media", json!({"op":"stop"}));
}

#[test]
#[ignore = "仅云端真实TS在线但远控监听关闭"]
fn tailnet_online_without_listener_reports_service_unreachable() {
    let pair = Pair::new();
    request(&pair.host, "tailnet_media", json!({"op":"stop"}));
    let status = request(&pair.host, "tailnet_media", json!({"op":"sessions"}));
    assert_eq!(status["listening"], false);
    assert!(status["address"].is_null());
    let route = pair.route("media_session");
    let started = request(
        &pair.client,
        "connect",
        json!({"route_id":route["route_id"],
        "target_device_id":pair.client_peer,"requested_grant":"media_session","user_confirmed":true}),
    );
    let ended = wait(Duration::from_secs(15), || {
        let state = Pair::state(&pair.client, started["session_id"].as_str().unwrap());
        (state["status"] == "media_terminated").then_some(state)
    });
    assert_eq!(ended["error"], "tailnet_service_unreachable");
    assert!(
        request(&pair.host, "tailnet_media", json!({"op":"sessions"}))["sessions"]
            .as_array()
            .unwrap()
            .is_empty()
    );
}
