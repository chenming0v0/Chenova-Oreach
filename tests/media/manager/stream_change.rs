// SPDX-License-Identifier: AGPL-3.0-only
mod stream_support;
mod support;
use oreach_media_api::*;
use std::{
    sync::atomic::Ordering,
    time::{Duration, Instant},
};
use stream_support::*;
use support::*;

#[test]
fn two_changes_preserve_approval_route_hold_and_retire_old_callbacks() {
    let f = Fixture::new();
    let initial = snapshot(&f.client, &f.accepted);
    for (id, from, budget) in [(1, 1, 14000), (2, 2, 8000)] {
        let request = f.request(id, from, budget);
        assert_eq!(f.change(&request).outcome, StreamOutcomeV2::Pending);
        wait(|| f.status(Some(request.request_id.clone())).outcome == StreamOutcomeV2::Applied);
        let applied = f.status(Some(request.request_id.clone()));
        applied.validate().unwrap();
        assert_eq!(applied.stream_revision.get(), from + 1);
        assert_eq!(applied.applied_revision, Some(nz(from + 1)));
        let count = f.probe.starts.load(Ordering::SeqCst);
        assert_eq!(f.change(&request).outcome, StreamOutcomeV2::Applied);
        assert_eq!(f.probe.starts.load(Ordering::SeqCst), count);
        let mut conflict = request.clone();
        conflict.options.bitrate_kbps = 9000;
        assert_eq!(
            f.change(&conflict).error.unwrap().code,
            StreamErrorCodeV2::RequestConflict
        );
        f.streams
            .emit_old(BackendEvent::Error(err(MediaErrorCode::NativeFailure)));
        f.streams
            .emit_old(BackendEvent::StopRequested(StopReason::PeerClosed));
        f.streams.emit_old(BackendEvent::FramePresented {
            frame_index: u64::MAX,
            pts_us: 999,
            monotonic_us: 999,
        });
        std::thread::sleep(Duration::from_millis(30));
        let current = snapshot(&f.client, &f.accepted);
        assert_eq!(current.context, initial.context);
        assert_eq!(current.route, initial.route);
        assert_eq!(current.phase, MediaPhase::Streaming);
        assert_eq!(current.statistics.frames_presented, from + 1);
        assert_eq!(f.platform.pins.load(Ordering::SeqCst), 1);
        assert!(f.transports.1.lease.validate().is_ok());
        assert_eq!(f.client_route.opens.load(Ordering::SeqCst), 1);
        assert_eq!(f.host_route.opens.load(Ordering::SeqCst), 1);
        assert_eq!(f.client_route.base.closes.load(Ordering::SeqCst), 0);
    }
    let trace = f.probe.trace.lock().unwrap().clone();
    for order in [
        ["prepare", "client_joined"],
        ["client_joined", "client_quiesce"],
        ["host_joined", "host_activate"],
        ["host_activate", "client_activate"],
        ["client_activate", "restart"],
        ["restart", "host_finish"],
    ] {
        assert!(
            trace.iter().position(|e| *e == order[0]).unwrap()
                < trace.iter().position(|e| *e == order[1]).unwrap()
        );
    }
    f.stop();
    assert_eq!(f.platform.pins.load(Ordering::SeqCst), 0);
    assert_eq!(f.host_platform.pins.load(Ordering::SeqCst), 0);
    assert_eq!(f.client_route.base.closes.load(Ordering::SeqCst), 1);
    assert!(f.transports.1.lease.validate().is_err());
    assert_eq!(f.status(None).outcome, StreamOutcomeV2::Stopped);
    f.status(None).validate().unwrap();
}

#[test]
fn prepare_rejection_syntax_identity_busy_and_stale_are_non_destructive() {
    let f = Fixture::new();
    assert_eq!(
        f.client
            .request("media.stream.change", "{}")
            .unwrap_err()
            .code,
        MediaErrorCode::InvalidInput
    );
    let mut foreign = f.request(1, 1, 14000);
    foreign.session_id = "another_session".into();
    assert_eq!(
        f.client
            .request(
                "media.stream.change",
                &serde_json::to_string(&foreign).unwrap()
            )
            .unwrap_err()
            .code,
        MediaErrorCode::StaleGeneration
    );
    let stale = f.change(&f.request(2, 8, 14000));
    assert_eq!(
        stale.error.as_ref().unwrap().code,
        StreamErrorCodeV2::StaleRevision
    );
    assert_eq!(stale.from_stream_revision, Some(nz(8)));
    assert_eq!(stale.stream_revision, nz(1));
    stale.validate().unwrap();
    let mut unsupported = f.request(3, 1, 14000);
    unsupported.options.packet_size = 1008;
    unsupported.validate().unwrap();
    assert_eq!(f.change(&unsupported).outcome, StreamOutcomeV2::Unsupported);
    assert!(!f.probe.trace.lock().unwrap().contains(&"prepare"));
    f.probe.block.store(1, Ordering::SeqCst);
    f.probe.reject.store(true, Ordering::SeqCst);
    let r = f.request(4, 1, 14000);
    f.change(&r);
    wait(|| f.probe.reached.load(Ordering::SeqCst) == 1);
    assert_eq!(
        f.change(&f.request(5, 1, 8000)).error.unwrap().code,
        StreamErrorCodeV2::Busy
    );
    f.probe.release.store(true, Ordering::SeqCst);
    wait(|| f.status(Some(r.request_id.clone())).phase == StreamPhaseV2::Stable);
    let status = f.status(Some(r.request_id));
    assert_eq!(status.outcome, StreamOutcomeV2::Rejected);
    assert!(status.current_stream_usable);
    assert_eq!(f.probe.starts.load(Ordering::SeqCst), 1);
    assert_eq!(f.streams.stops.load(Ordering::SeqCst), 0);
    f.stop();
}

#[test]
fn stop_surface_capture_and_transport_revoke_win_at_each_long_stage() {
    cloud();
    for stage in [1, 9, 2, 3, 4, 5, 6, 8] {
        for revoke in 0..4 {
            let f = Fixture::new();
            f.probe.block.store(stage, Ordering::SeqCst);
            f.change(&f.request(1, 1, 14000));
            wait(|| f.probe.reached.load(Ordering::SeqCst) == stage);
            match revoke {
                0 => {
                    f.client
                        .request(
                            "media.stop",
                            &serde_json::to_string(&target(&f.accepted)).unwrap(),
                        )
                        .unwrap();
                }
                1 => {
                    f.platform.live.store(false, Ordering::SeqCst);
                    f.client.platform_lost(Some(SurfaceId(nz(7))), None);
                }
                2 => {
                    f.host_platform.live.store(false, Ordering::SeqCst);
                    f.host.platform_lost(None, Some(CaptureId(nz(9))));
                }
                _ => f.client.revoke_session(&f.descriptor.id),
            }
            if revoke == 2 {
                wait(|| {
                    matches!(
                        snapshot(&f.client, &f.accepted).phase,
                        MediaPhase::Stopping | MediaPhase::Closed
                    )
                });
            }
            let started = f.probe.starts.load(Ordering::SeqCst);
            f.probe.release.store(true, Ordering::SeqCst);
            wait(|| snapshot(&f.client, &f.accepted).phase == MediaPhase::Closed);
            assert_ne!(
                f.status(None).outcome,
                StreamOutcomeV2::Applied,
                "stage={stage}, revoke={revoke}"
            );
            assert!(!f.status(None).cleanup_pending);
            assert_eq!(f.probe.starts.load(Ordering::SeqCst), started);
            assert_eq!(f.platform.pins.load(Ordering::SeqCst), 0);
            f.client.shutdown().unwrap();
            f.host.shutdown().unwrap();
        }
    }
}

#[test]
fn after_drain_restart_failure_closes_session_and_preserves_error() {
    let f = Fixture::new();
    f.probe.fail_restart.store(true, Ordering::SeqCst);
    f.change(&f.request(1, 1, 14000));
    wait(|| snapshot(&f.client, &f.accepted).phase == MediaPhase::Closed);
    let status = f.status(None);
    assert_eq!(status.outcome, StreamOutcomeV2::Failed);
    assert_eq!(status.error.unwrap().code, StreamErrorCodeV2::PairingFailed);
    assert!(!status.current_stream_usable && !status.cleanup_pending);
    assert_eq!(f.probe.starts.load(Ordering::SeqCst), 1);
    f.client.shutdown().unwrap();
    f.host.shutdown().unwrap();
}

#[test]
fn missing_each_receipt_cannot_apply_and_receipt_timeout_stops() {
    cloud();
    for missing in 1..8 {
        let f = Fixture::new();
        f.probe.missing.store(missing, Ordering::SeqCst);
        f.change(&f.request(1, 1, 14000));
        wait(|| f.status(None).phase == StreamPhaseV2::AwaitingReceipts);
        std::thread::sleep(Duration::from_millis(80));
        let pending = f.status(None);
        assert_eq!(pending.outcome, StreamOutcomeV2::Pending);
        assert!(!pending.missing_evidence.is_empty());
        if missing == 7 {
            let end = Instant::now() + Duration::from_secs(15);
            while snapshot(&f.client, &f.accepted).phase != MediaPhase::Closed {
                assert!(Instant::now() < end);
                std::thread::sleep(Duration::from_millis(10));
            }
            assert_eq!(
                f.status(None).error.unwrap().code,
                StreamErrorCodeV2::ReceiptTimeout
            );
            assert_eq!(f.status(None).outcome, StreamOutcomeV2::Failed);
        }
        f.stop();
    }
}

#[test]
fn prepare_timeout_joins_late_work_and_aborts_without_draining() {
    let f = Fixture::new();
    f.probe.block.store(1, Ordering::SeqCst);
    f.change(&f.request(1, 1, 14000));
    let end = Instant::now() + Duration::from_secs(9);
    while f.status(None).phase != StreamPhaseV2::Stable {
        assert!(Instant::now() < end);
        std::thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(f.status(None).outcome, StreamOutcomeV2::Failed);
    assert!(f.status(None).current_stream_usable);
    assert_eq!(f.streams.stops.load(Ordering::SeqCst), 0);
    assert!(f.probe.trace.lock().unwrap().contains(&"abort_prepare"));
    f.stop();
}

#[test]
fn attempts_are_bounded_without_evicting_old_request_ids() {
    let f = Fixture::new();
    for id in 1..=256 {
        assert_eq!(
            f.change(&f.request(id, 9, 14000)).error.unwrap().code,
            StreamErrorCodeV2::StaleRevision
        );
    }
    assert_eq!(
        f.change(&f.request(257, 1, 14000)).error.unwrap().code,
        StreamErrorCodeV2::AttemptLimit
    );
    assert_eq!(
        f.change(&f.request(1, 9, 14000)).error.unwrap().code,
        StreamErrorCodeV2::StaleRevision
    );
    assert_eq!(f.probe.starts.load(Ordering::SeqCst), 1);
    f.stop();
}

#[test]
fn accepted_stop_and_awaiting_receipts_revocation_cannot_publish_applied() {
    for stage in [0, 7] {
        for revoke in 0..4 {
            let f = Fixture::new();
            f.probe.missing.store(7, Ordering::SeqCst);
            f.change(&f.request(1, 1, 14000));
            if stage == 7 {
                wait(|| f.status(None).phase == StreamPhaseV2::AwaitingReceipts);
            }
            match revoke {
                0 => {
                    f.client
                        .request(
                            "media.stop",
                            &serde_json::to_string(&target(&f.accepted)).unwrap(),
                        )
                        .unwrap();
                }
                1 => {
                    f.platform.live.store(false, Ordering::SeqCst);
                    f.client.platform_lost(Some(SurfaceId(nz(7))), None);
                }
                2 => {
                    f.host_platform.live.store(false, Ordering::SeqCst);
                    f.host.platform_lost(None, Some(CaptureId(nz(9))));
                }
                _ => f.client.revoke_session(&f.descriptor.id),
            }
            wait(|| snapshot(&f.client, &f.accepted).phase == MediaPhase::Closed);
            assert_ne!(f.status(None).outcome, StreamOutcomeV2::Applied);
            f.client.shutdown().unwrap();
            f.host.shutdown().unwrap();
        }
    }
}
#[test]
fn final_ack_is_required_and_decoder_recovery_invalidates_collected_frame() {
    for recover in [false, true] {
        let f = Fixture::new();
        f.probe.block.store(8, Ordering::SeqCst);
        f.change(&f.request(1, 1, 14000));
        wait(|| f.probe.reached.load(Ordering::SeqCst) == 8);
        assert_eq!(f.status(None).phase, StreamPhaseV2::Finalizing);
        assert_eq!(f.status(None).outcome, StreamOutcomeV2::Pending);
        assert!(f.status(None).missing_evidence.is_empty());
        if recover {
            f.probe.decoder_serial.store(2, Ordering::SeqCst);
            f.probe.release.store(true, Ordering::SeqCst);
        }
        let end = Instant::now() + Duration::from_secs(9);
        while snapshot(&f.client, &f.accepted).phase != MediaPhase::Closed {
            assert!(Instant::now() < end);
            std::thread::sleep(Duration::from_millis(10));
        }
        let outcome = f.status(None).outcome;
        // 两端的结果确认阶段同为 5 秒截止：未放行时 host 可能先超时并拆除会话，
        // client 按停止优先记为 Stopped；其余情况必须是 Failed。
        if recover || outcome != StreamOutcomeV2::Stopped {
            assert_eq!(outcome, StreamOutcomeV2::Failed);
        }
        if recover {
            assert_eq!(
                f.status(None).error.unwrap().code,
                StreamErrorCodeV2::ObservedMismatch
            );
        }
        f.client.shutdown().unwrap();
        f.host.shutdown().unwrap();
    }
}

#[test]
fn stop_retains_hold_and_cleanup_pending_until_real_join_completes() {
    let f = Fixture::new();
    f.probe.block.store(2, Ordering::SeqCst);
    f.probe.hold_join.store(true, Ordering::SeqCst);
    f.change(&f.request(1, 1, 14000));
    wait(|| f.probe.reached.load(Ordering::SeqCst) == 2);
    f.client
        .request(
            "media.stop",
            &serde_json::to_string(&target(&f.accepted)).unwrap(),
        )
        .unwrap();
    std::thread::sleep(Duration::from_millis(50));
    assert!(f.status(None).cleanup_pending);
    assert_eq!(snapshot(&f.client, &f.accepted).phase, MediaPhase::Stopping);
    assert_eq!(f.platform.pins.load(Ordering::SeqCst), 1);
    assert_eq!(f.client_route.base.closes.load(Ordering::SeqCst), 0);
    f.probe.release.store(true, Ordering::SeqCst);
    wait(|| snapshot(&f.client, &f.accepted).phase == MediaPhase::Closed);
    assert!(!f.status(None).cleanup_pending);
    assert_eq!(f.platform.pins.load(Ordering::SeqCst), 0);
    f.client.shutdown().unwrap();
    f.host.shutdown().unwrap();
}
#[test]
fn unexpected_host_disconnect_remains_a_session_stop() {
    let f = Fixture::new();
    f.probe.block.store(4, Ordering::SeqCst);
    f.change(&f.request(1, 1, 14000));
    wait(|| f.probe.reached.load(Ordering::SeqCst) == 4);
    let (context, events) = f.probe.host_events.lock().unwrap().clone().unwrap();
    events.emit(
        &context,
        BackendEvent::StopRequested(StopReason::PeerClosed),
    );
    wait(|| snapshot(&f.client, &f.accepted).phase == MediaPhase::Closed);
    assert_ne!(f.status(None).outcome, StreamOutcomeV2::Applied);
    f.client.shutdown().unwrap();
    f.host.shutdown().unwrap();
}

#[test]
fn changed_path_mtu_rejects_before_drain_on_either_endpoint() {
    for endpoint in [1, 2] {
        let f = Fixture::new();
        f.probe.mtu_failure.store(endpoint, Ordering::SeqCst);
        f.change(&f.request(1, 1, 14000));
        wait(|| f.status(None).phase == StreamPhaseV2::Stable);
        assert_eq!(f.status(None).outcome, StreamOutcomeV2::Rejected);
        assert_eq!(
            f.status(None).error.unwrap().code,
            StreamErrorCodeV2::ModeNotSupported
        );
        assert!(f.status(None).current_stream_usable);
        assert_eq!(f.streams.stops.load(Ordering::SeqCst), 0);
        assert_eq!(f.probe.starts.load(Ordering::SeqCst), 1);
        if endpoint == 1 {
            assert!(!f.probe.trace.lock().unwrap().contains(&"prepare"));
        }
        f.stop();
    }
}
#[test]
fn route_epoch_errors_ignore_retiring_key_but_stop_current_stream() {
    let f = Fixture::new();
    f.probe.block.store(2, Ordering::SeqCst);
    let first_key = StreamKey {
        context: snapshot(&f.client, &f.accepted).context,
        request_id: None,
        revision: nz(1),
    };
    let events = f.client.stream_route_events();
    f.change(&f.request(1, 1, 14000));
    wait(|| f.probe.reached.load(Ordering::SeqCst) == 2);
    events(
        &first_key,
        MediaChannel::Rtsp,
        err(MediaErrorCode::TransportClosed),
    );
    assert_eq!(
        snapshot(&f.client, &f.accepted).phase,
        MediaPhase::Streaming
    );
    f.probe.release.store(true, Ordering::SeqCst);
    wait(|| f.status(None).outcome == StreamOutcomeV2::Applied);
    events(
        &first_key,
        MediaChannel::Rtsp,
        err(MediaErrorCode::TransportClosed),
    );
    std::thread::sleep(Duration::from_millis(30));
    assert_eq!(
        snapshot(&f.client, &f.accepted).phase,
        MediaPhase::Streaming
    );
    let key = StreamKey {
        context: first_key.context,
        request_id: Some(StreamRequestId::new(format!("{:032x}", 1)).unwrap()),
        revision: nz(2),
    };
    events(
        &key,
        MediaChannel::Rtsp,
        err(MediaErrorCode::TransportClosed),
    );
    wait(|| snapshot(&f.client, &f.accepted).phase == MediaPhase::Closed);
    f.client.shutdown().unwrap();
    f.host.shutdown().unwrap();
}

#[test]
fn ordinary_stop_without_change_returns_a_valid_stopped_snapshot() {
    let f = Fixture::new();
    f.stop();
    let status = f.status(None);
    assert_eq!(status.outcome, StreamOutcomeV2::Stopped);
    assert_eq!(status.phase, StreamPhaseV2::Closed);
    assert!(status.request_id.is_none());
    assert!(!status.current_stream_usable && !status.cleanup_pending);
    assert!(!status.capability.can_change_current);
    status.validate().unwrap();
}

#[test]
fn unconfirmed_prepare_abort_stops_instead_of_reopening_input() {
    let f = Fixture::new();
    f.probe.block.store(1, Ordering::SeqCst);
    f.probe.hold_abort.store(true, Ordering::SeqCst);
    f.change(&f.request(1, 1, 14000));
    wait(|| f.probe.reached.load(Ordering::SeqCst) == 1);
    let deadline = Instant::now() + Duration::from_secs(30);
    while snapshot(&f.client, &f.accepted).phase != MediaPhase::Closed && Instant::now() < deadline
    {
        std::thread::sleep(Duration::from_millis(10));
    }
    let status = f.status(None);
    f.probe.release.store(true, Ordering::SeqCst);
    f.client.shutdown().unwrap();
    f.host.shutdown().unwrap();
    assert!(!status.current_stream_usable);
    assert_eq!(status.phase, StreamPhaseV2::Closed);
    assert_eq!(status.outcome, StreamOutcomeV2::Failed);
}
