// SPDX-License-Identifier: AGPL-3.0-only
mod cached_restart_support;
use cached_restart_support::*;
use oreach_media_api::*;
use serde_json::json;
use std::{
    sync::{atomic::Ordering, Arc},
    time::Duration,
};

#[test]
fn initial_pair_then_two_cached_restarts_keep_approval_route_surface_and_identity() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        let h = Harness::new(false);
        assert!(h.client.supported());
        let initial = h.initial().await;
        let identity = h.store.0.lock().unwrap().clone();
        let mut operations = vec![initial];
        for (revision, bitrate) in [(2, 14000), (3, 8000)] {
            h.stop().await;
            let op = operation(revision);
            h.fixture.command(json!({"busy": revision == 3}));
            let same_owner = h.client.clone();
            assert_eq!(
                same_owner
                    .restart(h.request(bitrate), h.key(revision), op.context.clone())
                    .await
                    .unwrap(),
                h.context.media_id
            );
            operations.push(op);
        }
        h.stop().await;
        assert_eq!(h.control.0.load(Ordering::Acquire), 1);
        assert_eq!(h.fixture.count("pair"), 1);
        assert_eq!(h.fixture.count("revalidate"), 2);
        assert_eq!(h.fixture.count("resume"), 1);
        assert_eq!(*h.store.0.lock().unwrap(), identity);
        assert!(!h.lease_signal.is_cancelled() && !h.route_signal.is_cancelled());
        {
            let calls = h.factory.calls.lock().unwrap();
            assert_eq!(
                calls
                    .iter()
                    .map(|call| call.2.bitrate_kbps)
                    .collect::<Vec<_>>(),
                [8000, 14000, 8000]
            );
            assert!(calls
                .iter()
                .all(|call| call.0 == SurfaceId(nz(5)) && call.1 == h.context));
        }
        for op in operations {
            assert_eq!(
                op.events
                    .0
                    .lock()
                    .unwrap()
                    .iter()
                    .filter(|event| matches!(event, BackendEvent::ConnectionStarted))
                    .count(),
                1
            );
        }
        let state = h.fixture.snapshot();
        let handles: Vec<_> = state["trace"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|entry| entry["call"] == "create")
            .map(|entry| entry["handle"].as_u64().unwrap())
            .collect();
        assert_eq!(handles, [1, 2, 3]);
        h.fixture.joined(3);
        // 完整停止并撤销旧批准后，同一客户端仍可通过原 start 接受普通新批准。
        h.lease_signal.cancel();
        h.route_signal.cancel();
        let mut fresh = h.request(8000);
        fresh.context.session_id = "fresh-approval".into();
        fresh.context.media_id = MediaSessionId(nz(10));
        fresh.context.wire_media_id = WireMediaId(nz(8));
        fresh.context.generation = Generation(nz(3));
        fresh.lease = Arc::new(
            SessionLease::from_authenticated(
                LeaseDescriptor {
                    id: fresh.context.session_id.clone(),
                    peer_device_id: "test-peer".into(),
                    generation: fresh.context.generation,
                },
                Arc::new(Signal::default()),
            )
            .unwrap(),
        );
        let mut route = h.route.descriptor().clone();
        route.route_id = RouteId(nz(2));
        route.context = fresh.context.clone();
        fresh.route = Arc::new(RouteLease::new(route, Arc::new(Signal::default())).unwrap());
        fresh.offer.session_id = fresh.context.session_id.clone();
        fresh.offer.media_id = fresh.context.wire_media_id;
        fresh.offer.generation = fresh.context.generation;
        let context = fresh.context.clone();
        h.fixture.command(json!({"busy": false}));
        h.client.start(fresh, operation(4).context).await.unwrap();
        h.client.stop(context, StopReason::User).await.unwrap();
        assert_eq!(h.control.0.load(Ordering::Acquire), 2);
        assert_eq!(h.fixture.count("pair"), 2);
        assert_eq!(h.fixture.count("revalidate"), 2);
        h.fixture.joined(4);
    });
}

#[test]
fn missing_optional_symbol_keeps_original_start_and_rejects_restart_before_drain() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        let h = Harness::new(true);
        assert!(!h.client.supported());
        let _initial = h.initial().await;
        let error = h
            .client
            .restart(h.request(14000), h.key(2), operation(2).context)
            .await
            .unwrap_err();
        assert_eq!(error.code, MediaErrorCode::Unsupported);
        assert_eq!(h.fixture.count("create"), 1);
        assert_eq!(h.fixture.count("stop"), 0);
        assert_eq!(h.fixture.count("start"), 1);
        h.stop().await;
        h.fixture.joined(1);
    });
}

#[test]
fn restart_waits_for_old_slot_join_and_destroy() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        let h = Harness::new(false);
        let _initial = h.initial().await;
        assert_eq!(
            h.client
                .restart(h.request(14000), h.key(2), operation(2).context)
                .await
                .unwrap_err()
                .code,
            MediaErrorCode::Busy
        );
        let blocked = h.fixture.block("stop");
        let client = h.client.clone();
        let context = h.context.clone();
        let stopped = tokio::spawn(async move { client.stop(context, StopReason::User).await });
        h.fixture.entered("stop", 1).await;
        assert_eq!(
            h.client
                .restart(h.request(14000), h.key(2), operation(2).context)
                .await
                .unwrap_err()
                .code,
            MediaErrorCode::Busy
        );
        assert_eq!(h.fixture.count("create"), 1);
        drop(blocked);
        stopped.await.unwrap().unwrap();
        h.client
            .restart(h.request(14000), h.key(2), operation(2).context)
            .await
            .unwrap();
        h.stop().await;
        h.fixture.joined(2);
    });
}

#[test]
fn restart_rejects_unrelated_resources_keys_and_reused_operation() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        let h = Harness::new(false);
        assert_eq!(
            h.client
                .restart(h.request(14000), h.key(2), operation(2).context)
                .await
                .unwrap_err()
                .code,
            MediaErrorCode::InvalidState
        );
        let first = h.initial().await;
        h.stop().await;
        for variant in 0..14 {
            let mut request = h.request(14000);
            let mut key = h.key(2);
            let mut op = operation(2).context;
            match variant {
                0 => key.revision = nz(1),
                1 => key.request_id = None,
                2 => key.context.session_id = "other-session".into(),
                3 => key.context.media_id = MediaSessionId(nz(88)),
                4 => key.context.wire_media_id = WireMediaId(nz(88)),
                5 => key.context.generation = Generation(nz(88)),
                6 => {
                    request.lease = Arc::new(
                        SessionLease::from_authenticated(
                            h.lease.descriptor().clone(),
                            h.lease_signal.clone(),
                        )
                        .unwrap(),
                    )
                }
                7 => {
                    request.route = Arc::new(
                        RouteLease::new(h.route.descriptor().clone(), h.route_signal.clone())
                            .unwrap(),
                    )
                }
                8 => request.surface_id = SurfaceId(nz(99)),
                9 => request.offer.server_certificate_sha256 = "cd".repeat(32),
                10 => request.offer.app.app_name = "Other".into(),
                11 => op = first.context.clone(),
                12 => op.events = first.context.events.clone(),
                13 => request.options.packet_size = 512,
                _ => unreachable!(),
            }
            assert!(
                h.client.restart(request, key, op).await.is_err(),
                "variant={variant}"
            );
            assert_eq!(h.fixture.count("create"), 1);
        }
        let op = operation(2);
        h.client
            .restart(h.request(14000), h.key(2), op.context.clone())
            .await
            .unwrap();
        h.stop().await;
        let mut duplicate = h.key(3);
        duplicate.request_id = h.key(2).request_id;
        assert_eq!(
            h.client
                .restart(h.request(8000), duplicate, operation(3).context)
                .await
                .unwrap_err()
                .code,
            MediaErrorCode::StaleGeneration
        );
        assert_eq!(h.fixture.count("create"), 2);
        h.fixture.joined(2);
    });
}

#[test]
fn missing_or_changed_cache_fails_without_second_pin_or_identity_rewrite() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        for key in [
            "gamestream/v1/local/client_unique_id",
            "gamestream/v1/test-peer/client_unique_id",
            "gamestream/v1/test-peer/client_certificate_pem",
            "gamestream/v1/test-peer/client_private_key_pem",
            "gamestream/v1/test-peer/server_certificate_der",
            "changed-server",
        ] {
            let h = Harness::new(false);
            let _first = h.initial().await;
            h.stop().await;
            if key == "changed-server" {
                h.store
                    .write("gamestream/v1/test-peer/server_certificate_der", b"changed")
                    .unwrap();
            } else {
                h.store.remove(key).unwrap();
            }
            let before = h.store.0.lock().unwrap().clone();
            let result = h
                .client
                .restart(h.request(14000), h.key(2), operation(2).context)
                .await
                .unwrap_err();
            assert_eq!(
                result.code,
                if key == "changed-server" {
                    MediaErrorCode::CertificateChanged
                } else {
                    MediaErrorCode::PairingFailed
                }
            );
            assert_eq!(*h.store.0.lock().unwrap(), before);
            assert_eq!(h.control.0.load(Ordering::Acquire), 1);
            assert_eq!(h.fixture.count("pair"), 1);
            h.stop().await;
            h.fixture.joined(2);
        }
    });
}

#[test]
fn failure_at_each_native_restart_stage_reclaims_every_owner() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        for stage in [
            "configure",
            "revalidate",
            "list",
            "launch",
            "resume",
            "start",
        ] {
            let h = Harness::new(false);
            let _first = h.initial().await;
            h.stop().await;
            h.fixture
                .command(json!({"fault": stage, "busy": stage == "resume"}));
            assert_eq!(
                h.client
                    .restart(h.request(14000), h.key(2), operation(2).context)
                    .await
                    .unwrap_err()
                    .code,
                MediaErrorCode::NativeFailure,
                "{stage}"
            );
            h.stop().await;
            h.fixture.joined(2);
            h.fixture.command(json!({"fault": ""}));
            assert_eq!(
                h.client
                    .restart(h.request(8000), h.key(3), operation(3).context)
                    .await
                    .unwrap_err()
                    .code,
                MediaErrorCode::InvalidState
            );
            assert_eq!(h.control.0.load(Ordering::Acquire), 1);
        }
    });
}

#[test]
fn cancellation_at_each_native_restart_stage_waits_for_cleanup() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        for stage in [
            "configure",
            "revalidate",
            "list",
            "launch",
            "resume",
            "start",
        ] {
            let h = Harness::new(false);
            let _first = h.initial().await;
            h.stop().await;
            let entered = h.fixture.count(stage) + 1;
            h.fixture.command(json!({"busy": stage == "resume"}));
            let _blocked = h.fixture.block(stage);
            let client = h.client.clone();
            let request = h.request(14000);
            let key = h.key(2);
            let op = operation(2);
            let context = op.context.clone();
            let pending = tokio::spawn(async move { client.restart(request, key, context).await });
            h.fixture.entered(stage, entered).await;
            op.signal.cancel();
            let result = tokio::time::timeout(Duration::from_secs(3), pending)
                .await
                .unwrap()
                .unwrap();
            assert_eq!(
                result.unwrap_err().code,
                MediaErrorCode::Cancelled,
                "{stage}"
            );
            h.stop().await;
            h.fixture.joined(2);
            assert_eq!(h.control.0.load(Ordering::Acquire), 1);
            assert!(!h.lease_signal.is_cancelled() && !h.route_signal.is_cancelled());
        }
    });
}

#[test]
fn revoked_lease_route_or_surface_cannot_be_restored_by_a_new_request() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        for resource in ["lease", "route", "surface", "operation"] {
            let h = Harness::new(false);
            let _first = h.initial().await;
            h.stop().await;
            let op = operation(2);
            match resource {
                "lease" => h.lease_signal.cancel(),
                "route" => h.route_signal.cancel(),
                "surface" => h.factory.live.store(false, Ordering::Release),
                "operation" => op.signal.cancel(),
                _ => unreachable!(),
            }
            assert!(h
                .client
                .restart(h.request(14000), h.key(2), op.context)
                .await
                .is_err());
            h.stop().await;
            assert_eq!(h.fixture.snapshot()["handles"], 0);
            assert_eq!(h.fixture.count("start"), 1);
            assert_eq!(h.fixture.count("pair"), 1);
        }
    });
}

#[test]
fn failed_native_or_sink_join_keeps_slot_busy_until_stop_retry_succeeds() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        for stage in ["stop", "sink", "destroy"] {
            let h = Harness::new(false);
            let _first = h.initial().await;
            if stage == "sink" {
                h.factory.fail_close.store(true, Ordering::Release);
            } else {
                h.fixture.command(json!({"fault": stage, "code": -4}));
            }
            assert_eq!(
                h.client
                    .stop(h.context.clone(), StopReason::User)
                    .await
                    .unwrap_err()
                    .code,
                MediaErrorCode::Busy
            );
            assert_eq!(h.fixture.snapshot()["handles"], 1);
            assert_eq!(
                h.client
                    .restart(h.request(14000), h.key(2), operation(2).context)
                    .await
                    .unwrap_err()
                    .code,
                MediaErrorCode::Busy
            );
            h.factory.fail_close.store(false, Ordering::Release);
            h.fixture.command(json!({"fault": ""}));
            h.stop().await;
            assert_eq!(h.fixture.snapshot()["handles"], 0);
            h.client
                .restart(h.request(14000), h.key(2), operation(2).context)
                .await
                .unwrap();
            h.stop().await;
            assert_eq!(h.fixture.snapshot()["handles"], 0);
            assert_eq!(h.fixture.count("sink_close"), 2);
        }
    });
}

#[test]
fn changed_actual_app_and_terminal_success_never_create_a_restartable_stream() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        for case in ["app", "terminal"] {
            let h = Harness::new(false);
            let _first = h.initial().await;
            h.stop().await;
            h.fixture.command(if case == "app" {
                json!({"app_id": 2})
            } else {
                json!({"terminal_on_start": true})
            });
            let result = h
                .client
                .restart(h.request(14000), h.key(2), operation(2).context)
                .await
                .unwrap_err();
            assert_eq!(
                result.code,
                if case == "app" {
                    MediaErrorCode::AppNotFound
                } else {
                    MediaErrorCode::Cancelled
                }
            );
            h.stop().await;
            h.fixture.joined(2);
        }
    });
}

#[test]
fn abandoned_restart_future_is_still_joined_by_stop() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        let h = Harness::new(false);
        let _first = h.initial().await;
        h.stop().await;
        let _blocked = h.fixture.block("revalidate");
        let client = h.client.clone();
        let request = h.request(14000);
        let key = h.key(2);
        let op = operation(2);
        let context = op.context.clone();
        let pending = tokio::spawn(async move { client.restart(request, key, context).await });
        h.fixture.entered("revalidate", 1).await;
        pending.abort();
        op.signal.cancel();
        h.stop().await;
        h.fixture.joined(2);
        assert_eq!(h.fixture.count("start"), 1);
    });
}

#[test]
fn restart_checks_v2_datagram_overhead_before_allocating_native() {
    let _serial = SERIAL.lock().unwrap();
    runtime().block_on(async {
        let mut h = Harness::new(false);
        let mut descriptor = h.route.descriptor().clone();
        descriptor.max_datagram_size = Some(1024 + 10);
        h.route = Arc::new(RouteLease::new(descriptor, h.route_signal.clone()).unwrap());
        let _first = h.initial().await;
        h.stop().await;
        let failure = h
            .client
            .restart(h.request(14000), h.key(2), operation(2).context)
            .await
            .unwrap_err();
        assert_eq!(failure.code, MediaErrorCode::MtuUnsupported);
        assert_eq!(h.fixture.count("create"), 1);
        h.fixture.joined(1);
    });
}
