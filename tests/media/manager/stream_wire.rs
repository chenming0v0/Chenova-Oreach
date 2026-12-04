// SPDX-License-Identifier: AGPL-3.0-only
mod stream_support;
mod support;
use oreach_core::media::*;
use oreach_media_api::*;
use serde_json::{json, Value};
use std::{
    sync::{
        atomic::{AtomicUsize, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
use stream_support::*;
use support::*;

struct Peer {
    manager: MediaManager,
    accepted: OperationAccepted,
    descriptor: LeaseDescriptor,
    context: MediaContext,
    stream: ornova::MediaStream,
    session: ornova::MediaSession,
    transport: RouteTransport,
    probe: Arc<Probe>,
    input: Vec<u8>,
    _client_fixture: std::sync::MutexGuard<'static, ()>,
}
impl Peer {
    fn new(profile: ornova::MediaControlProfile, adapters: bool) -> Self {
        let client_fixture = client_fixture_lock();
        cloud();
        let host = ornova::Identity::generate().unwrap();
        let client = ornova::Identity::generate().unwrap();
        let host_key = host.public_key();
        let client_key = client.public_key();
        let mut listener = ornova::DirectListener::bind_with_grant_profile(
            host,
            "127.0.0.1:0".parse().unwrap(),
            None,
            Some(client_key),
            ornova::Grant::MediaSession,
            profile,
        )
        .unwrap();
        let invite = listener.invite().unwrap();
        let join = std::thread::spawn(move || {
            listener
                .accept(Duration::from_secs(10))
                .unwrap()
                .into_media()
                .unwrap()
        });
        let approved = ManualMediaInvitation::connect(
            client,
            &invite,
            host_key,
            true,
            ornova::CancelHandle::new(),
            Duration::from_secs(10),
        )
        .unwrap();
        let descriptor = approved.descriptor().clone();
        let session = join.join().unwrap();
        let stream = session.open_bi(Duration::from_secs(2)).unwrap();
        let manager = MediaManager::new(Platform::new());
        let transport = manager.authorize(approved).unwrap();
        let probe = Arc::new(Probe::default());
        let client = Arc::new(Streams {
            probe: probe.clone(),
            ordinary: Client::default(),
            callbacks: Mutex::new(vec![]),
            lease: Mutex::new(None),
            stops: AtomicUsize::new(0),
            operations: Mutex::new(vec![]),
        });
        let route = Arc::new(EpochRoute {
            base: Route::default(),
            probe: probe.clone(),
            host: false,
            opens: AtomicUsize::new(0),
            epoch: AtomicUsize::new(0),
        });
        manager
            .configure(MediaAdapters {
                client: Some(client.clone()),
                route: Some(route.clone()),
                route_kinds: vec![RouteKind::Quic],
                ..Default::default()
            })
            .unwrap();
        if adapters {
            manager
                .configure_stream_v2(StreamAdaptersV2 {
                    client: Some(client),
                    route: Some(route),
                    observation: Some(Arc::new(Observer(probe.clone()))),
                    ..Default::default()
                })
                .unwrap();
        }
        manager
            .configure_stream_route_validation(Arc::new(|r| r.validate()))
            .unwrap();
        let context = MediaContext {
            media_id: MediaSessionId(nz(700)),
            wire_media_id: WireMediaId(nz(77)),
            session_id: descriptor.id.clone(),
            generation: descriptor.generation,
        };
        let mut peer = Self {
            manager,
            accepted: OperationAccepted {
                schema_version: SchemaVersion,
                operation_id: OperationId(nz(1)),
                media_id: MediaSessionId(nz(1)),
                generation: descriptor.generation,
            },
            descriptor,
            context,
            stream,
            session,
            transport,
            probe,
            input: vec![],
            _client_fixture: client_fixture,
        };
        peer.send(serde_json::to_value(offer(&peer.context, 47989)).unwrap());
        if profile == ornova::MediaControlProfile::StreamV2 {
            peer.send(peer.features());
        }
        wait(|| peer.manager.received_offer().is_ok());
        peer.accepted = serde_json::from_str(
            &peer
                .manager
                .request(
                    "media.client.start",
                    &serde_json::to_string(&ClientStartRequest {
                        schema_version: SchemaVersion,
                        session_id: peer.descriptor.id.clone(),
                        generation: peer.descriptor.generation,
                        offer: peer.manager.received_offer().unwrap(),
                        surface_id: SurfaceId(nz(7)),
                        options: options(8000),
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap();
        wait(|| snapshot(&peer.manager, &peer.accepted).phase == MediaPhase::Streaming);
        if profile == ornova::MediaControlProfile::StreamV2 {
            assert_eq!(peer.recv()["schema"], "oreach.media.features");
        }
        peer
    }
    fn features(&self) -> Value {
        json!({"schema":"oreach.media.features","version":2,"session_id":self.descriptor.id,"generation":1,
            "wire_media_id":77,"role":"host","features":{"stream_change":2,"route_epoch":2,"host_receipt":2,"paired_restart":0,"future_key":99}})
    }
    fn send(&mut self, value: Value) {
        let body = serde_json::to_vec(&value).unwrap();
        self.stream
            .write(&(body.len() as u32).to_be_bytes())
            .unwrap();
        self.stream.write(&body).unwrap();
    }
    fn recv(&mut self) -> Value {
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            if self.input.len() >= 4 {
                let size = u32::from_be_bytes(self.input[..4].try_into().unwrap()) as usize;
                if self.input.len() >= size + 4 {
                    let value = serde_json::from_slice(&self.input[4..size + 4]).unwrap();
                    self.input.drain(..size + 4);
                    return value;
                }
            }
            assert!(Instant::now() < deadline);
            match self.stream.read(Duration::from_millis(100)) {
                Ok(Some(data)) => self.input.extend(data),
                Err(ornova::Error::Timeout) => {}
                result => panic!("控制流读取失败: {result:?}"),
            }
        }
    }
    fn change(&self) -> StreamStatusV2 {
        serde_json::from_str(
            &self
                .manager
                .request(
                    "media.stream.change",
                    &serde_json::to_string(&StreamChangeRequestV2 {
                        schema_version: StreamSchemaVersion,
                        session_id: self.descriptor.id.clone(),
                        target: target(&self.accepted),
                        request_id: StreamRequestId::new("a".repeat(32)).unwrap(),
                        expected_stream_revision: nz(1),
                        options: options(14000),
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap()
    }
    fn status(&self) -> StreamStatusV2 {
        serde_json::from_str(
            &self
                .manager
                .request(
                    "media.stream.status",
                    &serde_json::to_string(&StreamStatusRequestV2 {
                        schema_version: StreamSchemaVersion,
                        session_id: self.descriptor.id.clone(),
                        target: target(&self.accepted),
                        request_id: None,
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap()
    }
    fn finish(&self) {
        self.manager.shutdown().unwrap();
        self.session.close().unwrap();
    }
}
#[test]
fn legacy_change_sends_zero_bytes_and_missing_adapters_keep_stream() {
    for (profile, adapters) in [
        (ornova::MediaControlProfile::Legacy, true),
        (ornova::MediaControlProfile::StreamV2, false),
    ] {
        let mut peer = Peer::new(profile, adapters);
        assert_eq!(peer.change().outcome, StreamOutcomeV2::Unsupported);
        assert!(matches!(
            peer.stream.read(Duration::from_millis(150)),
            Err(ornova::Error::Timeout)
        ));
        assert_eq!(
            snapshot(&peer.manager, &peer.accepted).phase,
            MediaPhase::Streaming
        );
        assert_eq!(peer.probe.starts.load(Ordering::SeqCst), 1);
        peer.finish();
    }
}
#[test]
fn strict_envelopes_ignore_stale_identity_phase_and_reject_invalid_fields() {
    let mut peer = Peer::new(ornova::MediaControlProfile::StreamV2, true);
    assert_eq!(peer.change().outcome, StreamOutcomeV2::Pending);
    let prepare = peer.recv();
    assert_eq!(prepare["body"]["kind"], "prepare");
    let mut ready = prepare.clone();
    ready["body"] = json!({"kind":"ready","permit_id":"d".repeat(32),"old_session_serial":1,"prepare_ttl_ms":20000});
    for field in [
        "session_id",
        "generation",
        "wire_media_id",
        "request_id",
        "from_stream_revision",
        "to_stream_revision",
    ] {
        let mut stale = ready.clone();
        stale[field] = if matches!(field, "session_id" | "request_id") {
            json!("e".repeat(32))
        } else {
            json!(99)
        };
        // from 必须小于 to 才是语义陈旧，格式无效由下一段单测覆盖。
        if field == "from_stream_revision" {
            stale["to_stream_revision"] = json!(100);
        }
        peer.send(stale);
    }
    let mut early = prepare.clone();
    early["body"] = json!({"kind":"result_ack","permit_id":"d".repeat(32),"status":"applied"});
    peer.send(early);
    std::thread::sleep(Duration::from_millis(100));
    assert_eq!(peer.status().phase, StreamPhaseV2::Preparing);
    assert!(peer.transport.lease.validate().is_ok());
    peer.send(ready.clone());
    assert_eq!(peer.recv()["body"]["kind"], "commit");
    // 重复 ready 无额外 drain；未知字段属于帧语法失败，必须撤销授权。
    peer.send(ready.clone());
    ready["body"]["unexpected"] = json!(true);
    peer.send(ready);
    wait(|| snapshot(&peer.manager, &peer.accepted).phase == MediaPhase::Closed);
    assert_eq!(peer.probe.starts.load(Ordering::SeqCst), 1);
    peer.finish();
}
#[test]
fn features_are_frozen_and_changed_hello_closes_authenticated_session() {
    let mut peer = Peer::new(ornova::MediaControlProfile::StreamV2, true);
    peer.send(peer.features());
    std::thread::sleep(Duration::from_millis(30));
    assert!(peer.transport.lease.validate().is_ok());
    let mut changed = peer.features();
    changed["features"]["host_receipt"] = json!(0);
    peer.send(changed);
    wait(|| snapshot(&peer.manager, &peer.accepted).phase == MediaPhase::Closed);
    peer.finish();
}

#[path = "../../../engine/core/tests/support/tailnet_media.rs"]
mod tailnet;
#[test]
#[ignore = "需真实云端双tsnet节点/testcontrol；按独立入口执行，不能将ignore计为通过"]
fn tailnet_server_first_profile_and_revocation_at_stream_stages() {
    for stage in [1, 9, 2, 3, 4, 5, 6, 7, 8] {
        println!("tailnet_stream_stage={stage} started");
        let platform = Platform::new();
        let mut pair = tailnet::Pair::with_platform(platform.clone());
        tailnet::request(&pair.host, "tailnet_media", json!({"op":"stop"}));
        tailnet::request(
            &pair.host,
            "tailnet_media",
            json!({"op":"listen","port":46980}),
        );
        pair.port = 46980;
        let (host_owner, client_owner) = pair.approved();
        assert_eq!(
            host_owner.media_control_profile(),
            StreamControlProfile::StreamV2
        );
        assert_eq!(
            client_owner.media_control_profile(),
            StreamControlProfile::StreamV2
        );
        let descriptor = client_owner.lease().descriptor().clone();
        let host = pair.host.media_manager().unwrap();
        let client = pair.client.media_manager().unwrap();
        let probe = Arc::new(Probe::default());
        probe.block.store(stage, Ordering::SeqCst);
        if stage == 7 {
            probe.missing.store(7, Ordering::SeqCst);
        }
        let backend = Arc::new(Host {
            probe: probe.clone(),
            stopped: AtomicUsize::new(0),
        });
        let streams = Arc::new(Streams {
            probe: probe.clone(),
            ordinary: Client::default(),
            callbacks: Mutex::new(vec![]),
            lease: Mutex::new(None),
            stops: AtomicUsize::new(0),
            operations: Mutex::new(vec![]),
        });
        let route = |host| {
            Arc::new(EpochRoute {
                base: Route::default(),
                probe: probe.clone(),
                host,
                opens: AtomicUsize::new(0),
                epoch: AtomicUsize::new(0),
            })
        };
        let hr = route(true);
        let cr = route(false);
        host.configure(MediaAdapters {
            host: Some(backend.clone()),
            route: Some(hr.clone()),
            host_base_port: Some(47989),
            route_kinds: vec![RouteKind::Tailnet],
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(|_, r| r.validate()),
                pairing_completed: Arc::new(|_, _| Box::pin(async { Ok(()) })),
            })),
            ..Default::default()
        })
        .unwrap();
        host.configure_stream_v2(StreamAdaptersV2 {
            host: Some(backend),
            route: Some(hr),
            ..Default::default()
        })
        .unwrap();
        client
            .configure(MediaAdapters {
                client: Some(streams.clone()),
                route: Some(cr.clone()),
                route_kinds: vec![RouteKind::Tailnet],
                ..Default::default()
            })
            .unwrap();
        client
            .configure_stream_v2(StreamAdaptersV2 {
                client: Some(streams),
                route: Some(cr),
                observation: Some(Arc::new(Observer(probe.clone()))),
                ..Default::default()
            })
            .unwrap();
        host.configure_stream_route_validation(Arc::new(|r| r.validate()))
            .unwrap();
        client
            .configure_stream_route_validation(Arc::new(|r| r.validate()))
            .unwrap();
        let ha: OperationAccepted = serde_json::from_str(
            &host
                .request(
                    "media.host.prepare",
                    &serde_json::to_string(&HostPrepareRequest {
                        schema_version: SchemaVersion,
                        session_id: descriptor.id.clone(),
                        generation: descriptor.generation,
                        options: HostOptions {
                            display_id: "test".into(),
                            capture_id: Some(CaptureId(nz(9))),
                            audio: AudioMode::Muted,
                            allow_input: true,
                        },
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap();
        wait(|| client.received_offer().is_ok());
        let ca: OperationAccepted = serde_json::from_str(
            &client
                .request(
                    "media.client.start",
                    &serde_json::to_string(&ClientStartRequest {
                        schema_version: SchemaVersion,
                        session_id: descriptor.id.clone(),
                        generation: descriptor.generation,
                        offer: client.received_offer().unwrap(),
                        surface_id: SurfaceId(nz(7)),
                        options: options(8000),
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap();
        let status = || -> StreamStatusV2 {
            serde_json::from_str(
                &client
                    .request(
                        "media.stream.status",
                        &serde_json::to_string(&StreamStatusRequestV2 {
                            schema_version: StreamSchemaVersion,
                            session_id: descriptor.id.clone(),
                            target: target(&ca),
                            request_id: None,
                        })
                        .unwrap(),
                    )
                    .unwrap(),
            )
            .unwrap()
        };
        wait(|| {
            snapshot(&client, &ca).phase == MediaPhase::Streaming
                && status().capability.can_change_current
        });
        client
            .request(
                "media.stream.change",
                &serde_json::to_string(&StreamChangeRequestV2 {
                    schema_version: StreamSchemaVersion,
                    session_id: descriptor.id.clone(),
                    target: target(&ca),
                    request_id: StreamRequestId::new("a".repeat(32)).unwrap(),
                    expected_stream_revision: nz(1),
                    options: options(14000),
                })
                .unwrap(),
            )
            .unwrap();
        if stage == 7 {
            wait(|| status().phase == StreamPhaseV2::AwaitingReceipts);
        } else {
            wait(|| probe.reached.load(Ordering::SeqCst) == stage);
        }
        client_owner.cancel();
        probe.release.store(true, Ordering::SeqCst);
        wait(|| {
            snapshot(&client, &ca).phase == MediaPhase::Closed
                && snapshot(&host, &ha).phase == MediaPhase::Closed
        });
        assert_ne!(status().outcome, StreamOutcomeV2::Applied);
        assert!(client_owner.lease().validate().is_err());
        assert!(host_owner.lease().validate().is_err());
        // Closed 后授权回收线程仍可能尚未 join；沿原五秒预算只重试 Busy。
        for manager in [&client, &host] {
            wait(|| match manager.shutdown() {
                Ok(()) => true,
                Err(error) if error.code == MediaErrorCode::Busy => false,
                Err(error) => panic!("阶段 {stage} 关闭失败: {error:?}"),
            });
        }
        println!("tailnet_stream_stage={stage} revoked_and_joined");
    }
}
