// SPDX-License-Identifier: AGPL-3.0-only
mod support;
use oreach_core::media::*;
use oreach_media_api::*;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};
use std::time::Duration;
use support::*;
#[derive(Default)]
struct Host {
    armed: AtomicBool,
    submitted: AtomicBool,
    verified: AtomicBool,
    interrupted: AtomicBool,
    prepared: Mutex<Option<HostPrepared>>,
}
impl HostBackend for Host {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn prepare(&self, r: HostPrepare, _: OperationContext) -> MediaFuture<'_, HostPrepared> {
        Box::pin(async move {
            r.validate()?;
            let prepared = HostPrepared {
                schema_version: SchemaVersion,
                offer: offer(&r.context, r.endpoint.base_port),
                context: r.context,
                endpoint: r.endpoint,
            };
            *self.prepared.lock().unwrap() = Some(prepared.clone());
            Ok(prepared)
        })
    }
    fn arm_pairing(
        &self,
        lease: Arc<SessionLease>,
        _: AttemptKey,
        r: PairPrepare,
        _: OperationContext,
    ) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            lease.validate()?;
            r.validate()?;
            self.armed.store(true, Ordering::SeqCst);
            Ok(())
        })
    }
    fn submit_pairing_pin(
        &self,
        lease: Arc<SessionLease>,
        _: PairingPin,
        op: OperationContext,
    ) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            lease.validate()?;
            assert!(self.armed.load(Ordering::SeqCst));
            self.submitted.store(true, Ordering::SeqCst);
            while !self.verified.load(Ordering::SeqCst) && !op.cancellation.is_cancelled() {
                tokio::time::sleep(Duration::from_millis(2)).await;
            }
            Ok(())
        })
    }
    fn cancel_pairing(&self, _: &AttemptKey) -> MediaResult<()> {
        Ok(())
    }
    fn interrupt(&self, _: &MediaContext) {
        self.interrupted.store(true, Ordering::SeqCst);
    }
    fn stop(&self, _: MediaContext, _: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
}
struct PairClient {
    control: Arc<dyn PairingControl>,
    done: AtomicBool,
    late_rejected: AtomicBool,
}
impl ClientBackend for PairClient {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn start(&self, r: ClientStart, op: OperationContext) -> MediaFuture<'_, MediaSessionId> {
        Box::pin(async move {
            r.validate()?;
            let message = PairingMessage {
                schema_version: SchemaVersion,
                session_id: r.context.session_id.clone(),
                media_id: r.context.wire_media_id,
                generation: r.context.generation,
                attempt_id: "attempt-58".into(),
                payload: PairingPayload::Prepare {
                    request: PairPrepare {
                        client_unique_id: "0123456789abcdef".into(),
                        client_name: "cloud".into(),
                        pin: SecretPin::new("1234".into()).unwrap(),
                    },
                },
            };
            self.control.send(r.lease.clone(), message.clone()).await?;
            let armed = self
                .control
                .recv(
                    r.lease.clone(),
                    r.context.clone(),
                    message.attempt_id.clone(),
                    op.cancellation.clone(),
                )
                .await?;
            assert!(matches!(armed.payload, PairingPayload::Armed {}));
            self.control
                .send(
                    r.lease.clone(),
                    PairingMessage {
                        payload: PairingPayload::Completed {
                            success: true,
                            error: None,
                        },
                        ..message.clone()
                    },
                )
                .await?;
            self.late_rejected.store(
                self.control
                    .send(
                        r.lease.clone(),
                        PairingMessage {
                            payload: PairingPayload::Completed {
                                success: true,
                                error: None,
                            },
                            ..message
                        },
                    )
                    .await
                    .is_err(),
                Ordering::SeqCst,
            );
            self.done.store(true, Ordering::SeqCst);
            Ok(r.context.media_id)
        })
    }
    fn input(&self, r: &InputBatchRequest) -> MediaResult<InputAccepted> {
        Ok(InputAccepted {
            schema_version: SchemaVersion,
            accepted_count: r.events.len() as u32,
        })
    }
    fn interrupt(&self, _: &MediaContext) {}
    fn stop(&self, _: MediaContext, _: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
}
#[test]
fn real_authenticated_control_arms_before_pin_wait_and_rejects_completed_replay() {
    cloud();
    let (host_auth, client_auth) = approved_pair();
    let d = host_auth.descriptor().clone();
    let host_manager = MediaManager::new(Platform::new());
    let client_manager = MediaManager::new(Platform::new());
    let host_transport = host_manager.authorize(host_auth).unwrap();
    let _client_transport = client_manager.authorize(client_auth).unwrap();
    let host = Arc::new(Host::default());
    let verify = host.clone();
    host_manager
        .configure(MediaAdapters {
            host: Some(host.clone()),
            route: Some(Arc::new(Route::default())),
            host_base_port: Some(47989),
            route_kinds: vec![RouteKind::Quic],
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(|_, route| route.validate()),
                pairing_completed: Arc::new(move |lease, message| {
                    let verify = verify.clone();
                    Box::pin(async move {
                        lease.validate()?;
                        assert!(matches!(
                            message.payload,
                            PairingPayload::Completed { success: true, .. }
                        ));
                        verify.verified.store(true, Ordering::SeqCst);
                        Ok(())
                    })
                }),
            })),
            ..Default::default()
        })
        .unwrap();
    let a: OperationAccepted = serde_json::from_str(
        &host_manager
            .request(
                "media.host.prepare",
                &serde_json::to_string(&HostPrepareRequest {
                    schema_version: SchemaVersion,
                    session_id: d.id.clone(),
                    generation: d.generation,
                    options: HostOptions {
                        display_id: "test".into(),
                        capture_id: None,
                        audio: AudioMode::Muted,
                        allow_input: true,
                    },
                })
                .unwrap(),
            )
            .unwrap(),
    )
    .unwrap();
    wait(|| snapshot(&host_manager, &a).operation.state == OperationState::Succeeded);
    let prepared = host.prepared.lock().unwrap().clone().unwrap();
    let client = Arc::new(PairClient {
        control: client_manager.pairing_control(),
        done: AtomicBool::new(false),
        late_rejected: AtomicBool::new(false),
    });
    client_manager
        .configure(MediaAdapters {
            client: Some(client.clone()),
            route: Some(Arc::new(Route::default())),
            route_kinds: vec![RouteKind::Quic],
            ..Default::default()
        })
        .unwrap();
    wait(|| client_manager.received_offer().is_ok());
    assert_eq!(client_manager.received_offer().unwrap(), prepared.offer);
    let start = ClientStartRequest {
        schema_version: SchemaVersion,
        session_id: d.id.clone(),
        generation: d.generation,
        offer: prepared.offer,
        surface_id: SurfaceId(nz(1)),
        options: StreamOptions {
            width: 1280,
            height: 720,
            fps: 30,
            bitrate_kbps: 5000,
            codec: VideoCodec::H264,
            bit_depth: 8,
            hdr: false,
            audio: AudioMode::Muted,
            packet_size: 1024,
        },
    };
    let c: OperationAccepted = serde_json::from_str(
        &client_manager
            .request(
                "media.client.start",
                &serde_json::to_string(&start).unwrap(),
            )
            .unwrap(),
    )
    .unwrap();
    wait(|| host.verified.load(Ordering::SeqCst) && client.done.load(Ordering::SeqCst));
    assert!(host.submitted.load(Ordering::SeqCst));
    assert!(client.late_rejected.load(Ordering::SeqCst));
    // 管理器已取走控制流，路由owner现在能取得剩余唯一读者。
    struct Live;
    impl Cancellation for Live {
        fn cancel(&self) {}
        fn is_cancelled(&self) -> bool {
            false
        }
    }
    let _incoming = host_transport
        .incoming
        .take(Duration::from_secs(1), &Live)
        .unwrap();
    client_manager
        .request("media.stop", &serde_json::to_string(&target(&c)).unwrap())
        .unwrap();
    wait(|| snapshot(&client_manager, &c).phase == MediaPhase::Closed);
    host_manager.shutdown().unwrap();
    client_manager.shutdown().unwrap();
}
