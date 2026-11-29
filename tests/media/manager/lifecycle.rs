// SPDX-License-Identifier: AGPL-3.0-only
mod support;
use oreach_core::media::*;
use oreach_media_api::*;
use std::sync::{atomic::Ordering, Arc};
use support::*;
#[test]
fn cancellation_first_frame_generation_and_retry_keep_ownership() {
    cloud();
    let (remote, approved) = approved_pair();
    let descriptor = approved.descriptor().clone();
    let (remote_manager, _remote_transport) = ready_host(remote);
    let platform = Platform::new();
    let manager = MediaManager::new(platform.clone());
    let _transport = manager.authorize(approved).unwrap();
    let client = Arc::new(Client::default());
    client.wait.store(true, Ordering::SeqCst);
    client.stop_failures.store(1, Ordering::SeqCst);
    let route = Arc::new(Route::default());
    manager
        .configure(MediaAdapters {
            client: Some(client.clone()),
            route: Some(route.clone()),
            route_kinds: vec![RouteKind::Quic],
            ..Default::default()
        })
        .unwrap();
    let accepted = client_start(&manager, &descriptor).unwrap();
    wait(|| client.entered.load(Ordering::SeqCst));
    assert_eq!(
        client_start(&manager, &descriptor).unwrap_err().code,
        MediaErrorCode::Busy
    );
    wait(|| snapshot(&manager, &accepted).phase == MediaPhase::WaitingForFrame);
    assert_eq!(snapshot(&manager, &accepted).statistics.frames_presented, 0);
    client.emit(BackendEvent::FrameDecoded {
        frame_index: 1,
        pts_us: 100,
    });
    client.emit(BackendEvent::FramePresented {
        frame_index: 1,
        pts_us: 100,
        monotonic_us: 200,
    });
    client.emit(BackendEvent::FramePresented {
        frame_index: 1,
        pts_us: 100,
        monotonic_us: 201,
    });
    wait(|| snapshot(&manager, &accepted).phase == MediaPhase::Streaming);
    assert_eq!(snapshot(&manager, &accepted).statistics.frames_presented, 1);
    // 分页游标不得跳过未读事件；溢出后gap要求UI刷新snapshot。
    for _ in 0..520 {
        let before = snapshot(&manager, &accepted).last_seq;
        client.emit(BackendEvent::Statistics(
            snapshot(&manager, &accepted).statistics,
        ));
        wait(|| snapshot(&manager, &accepted).last_seq > before);
    }
    let page: EventsResponse = serde_json::from_str(
        &manager
            .request(
                "media.events",
                r#"{"schema_version":1,"after_seq":0,"max":2}"#,
            )
            .unwrap(),
    )
    .unwrap();
    assert!(page.gap);
    assert_eq!(page.events.len(), 2);
    assert!(page.next_after_seq < page.latest_seq);
    assert_eq!(page.next_after_seq, page.events.last().unwrap().seq);
    assert!(manager
        .request(
            "media.events",
            &format!(
                "{{\"schema_version\":1,\"after_seq\":{},\"max\":2}}",
                page.latest_seq + 1
            )
        )
        .is_err());
    let mut stale = target(&accepted);
    stale.generation = Generation(nz(2));
    assert_eq!(
        manager
            .request("media.stop", &serde_json::to_string(&stale).unwrap())
            .unwrap_err()
            .code,
        MediaErrorCode::StaleGeneration
    );
    let cancel = CancelRequest {
        schema_version: SchemaVersion,
        operation_id: accepted.operation_id,
    };
    manager
        .request("media.cancel", &serde_json::to_string(&cancel).unwrap())
        .unwrap();
    wait(|| snapshot(&manager, &accepted).operation.state == OperationState::Failed);
    assert!(client.interrupted.load(Ordering::SeqCst));
    assert_eq!(snapshot(&manager, &accepted).phase, MediaPhase::Stopping);
    assert_eq!(platform.pins.load(Ordering::SeqCst), 1);
    assert_eq!(client.stopped.load(Ordering::SeqCst), 0);
    manager
        .request(
            "media.stop",
            &serde_json::to_string(&target(&accepted)).unwrap(),
        )
        .unwrap();
    wait(|| snapshot(&manager, &accepted).phase == MediaPhase::Closed);
    let last = snapshot(&manager, &accepted).last_seq;
    client.emit(BackendEvent::FramePresented {
        frame_index: 2,
        pts_us: 300,
        monotonic_us: 400,
    });
    assert_eq!(snapshot(&manager, &accepted).last_seq, last);
    assert_eq!(platform.pins.load(Ordering::SeqCst), 0);
    assert_eq!(route.closes.load(Ordering::SeqCst), 1);
    assert_eq!(client.stopped.load(Ordering::SeqCst), 1);
    manager.shutdown().unwrap();
    remote_manager.shutdown().unwrap();
}
#[test]
fn no_media_consent_and_diagnostic_grant_are_rejected() {
    cloud();
    let identity = ornova::Identity::generate().unwrap();
    assert!(ManualMediaInvitation::create(
        identity,
        "127.0.0.1:0".parse().unwrap(),
        None,
        [1; 32],
        false
    )
    .is_err());
    let host = ornova::Identity::generate().unwrap();
    let client = ornova::Identity::generate().unwrap();
    let peer = host.public_key();
    let mut listener =
        ornova::DirectListener::bind(host, "127.0.0.1:0".parse().unwrap(), None).unwrap();
    let invite = listener.invite().unwrap();
    let join =
        std::thread::spawn(move || listener.accept(std::time::Duration::from_secs(10)).unwrap());
    let direct = ornova::DirectSession::connect_cancellable(
        client,
        &invite,
        std::time::Duration::from_secs(10),
        Some(peer),
        ornova::CancelHandle::new(),
    )
    .unwrap();
    assert!(ApprovedMedia::from_authenticated(
        direct,
        peer,
        true,
        true,
        std::time::Duration::from_secs(1)
    )
    .is_err());
    drop(join.join().unwrap());
}

#[test]
fn revoked_idle_authorization_retains_dispatcher_until_cleanup_retry() {
    use std::sync::atomic::AtomicUsize;
    cloud();
    let (host, client) = approved_pair();
    let manager = MediaManager::new(Platform::new());
    let peer = MediaManager::new(Platform::new());
    let transport = manager.authorize(host).unwrap();
    let _peer_transport = peer.authorize(client).unwrap();
    let closes = Arc::new(AtomicUsize::new(0));
    let cleanup = closes.clone();
    manager
        .configure(MediaAdapters {
            close_transport: Some(Arc::new(move || {
                let calls = cleanup.clone();
                Box::pin(async move {
                    if calls.fetch_add(1, Ordering::SeqCst) == 0 {
                        Err(err(MediaErrorCode::Busy))
                    } else {
                        Ok(())
                    }
                })
            })),
            ..Default::default()
        })
        .unwrap();
    let session = transport.lease.descriptor().id.clone();
    manager.revoke_session(&session);
    assert!(transport.lease.validate().is_err());
    wait(|| closes.load(Ordering::SeqCst) == 1);
    assert!(manager.configure(MediaAdapters::default()).is_err());
    // 第一次关闭失败仍保留原dispatcher；重试回收会调用同一闭包。
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
    loop {
        manager.revoke_session(&session);
        if closes.load(Ordering::SeqCst) == 2 {
            break;
        }
        assert!(std::time::Instant::now() < deadline);
        std::thread::sleep(std::time::Duration::from_millis(10));
    }
    loop {
        if manager.shutdown().is_ok() {
            break;
        }
        assert!(std::time::Instant::now() < deadline);
        std::thread::sleep(std::time::Duration::from_millis(10));
    }
    assert_eq!(closes.load(Ordering::SeqCst), 2);
    peer.shutdown().unwrap();
}
