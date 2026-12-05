// SPDX-License-Identifier: AGPL-3.0-only
#[path = "../../../tests/media/manager/support.rs"]
mod fixture;
#[path = "support/tailnet_media.rs"]
mod nodes;
use oreach_core::media::*;
use oreach_media_api::*;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc,
};

struct Client {
    control: Arc<dyn PairingControl>,
    done: AtomicBool,
}
impl ClientBackend for Client {
    fn capabilities(&self) -> RoleCapabilities {
        fixture::caps()
    }
    fn start(&self, r: ClientStart, op: OperationContext) -> MediaFuture<'_, MediaSessionId> {
        Box::pin(async move {
            r.validate()?;
            let message = PairingMessage {
                schema_version: SchemaVersion,
                session_id: r.context.session_id.clone(),
                media_id: r.context.wire_media_id,
                generation: r.context.generation,
                attempt_id: "tailnet-attempt-79".into(),
                payload: PairingPayload::Prepare {
                    request: PairPrepare {
                        client_unique_id: "tailnet-cloud".into(),
                        client_name: "cloud-control-fixture".into(),
                        client_certificate: "test-client-certificate".into(),
                    },
                },
            };
            let mut wrong = message.clone();
            wrong.session_id = "old-session".into();
            assert!(self.control.send(r.lease.clone(), wrong).await.is_err());
            let mut wrong = message.clone();
            wrong.generation = Generation(fixture::nz(2));
            assert!(self.control.send(r.lease.clone(), wrong).await.is_err());
            self.control.send(r.lease.clone(), message.clone()).await?;
            let armed = self
                .control
                .recv(
                    r.lease.clone(),
                    r.context.clone(),
                    message.attempt_id.clone(),
                    op.cancellation,
                )
                .await?;
            assert!(matches!(armed.payload, PairingPayload::Armed { .. }));
            let complete = PairingMessage {
                payload: PairingPayload::Completed {
                    success: true,
                    error: None,
                },
                ..message
            };
            self.control.send(r.lease.clone(), complete.clone()).await?;
            assert!(self.control.send(r.lease, complete).await.is_err());
            self.done.store(true, Ordering::Release);
            Ok(r.context.media_id)
        })
    }
    fn input(&self, r: &InputBatchRequest) -> MediaResult<InputAccepted> {
        r.validate()?;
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
#[ignore = "仅GitHub真实两tsnet节点；后端fixture仅观察控制调用，不呈现媒体"]
fn tailnet_real_offer_pairing_bytes_and_generation_isolation() {
    let pair = nodes::Pair::with_platform(fixture::Platform::new());
    let (host, client) = pair.approved();
    let hm = pair.host.media_manager().unwrap();
    let cm = pair.client.media_manager().unwrap();
    let completed = Arc::new(AtomicBool::new(false));
    let completed_hook = completed.clone();
    hm.configure(MediaAdapters {
        host: Some(Arc::new(fixture::ReadyHost)),
        route: Some(Arc::new(fixture::Route::default())),
        host_base_port: Some(47989),
        route_kinds: vec![RouteKind::Tailnet],
        host_hooks: Some(Arc::new(HostHooks {
            bind_route: Arc::new(|_, route| route.validate()),
            pairing_completed: Arc::new(move |lease, message| {
                let completed = completed_hook.clone();
                Box::pin(async move {
                    lease.validate()?;
                    assert!(matches!(
                        message.payload,
                        PairingPayload::Completed { success: true, .. }
                    ));
                    completed.store(true, Ordering::Release);
                    Ok(())
                })
            }),
        })),
        ..Default::default()
    })
    .unwrap();
    let descriptor = host.lease().descriptor().clone();
    let a: OperationAccepted = serde_json::from_str(
        &hm.request(
            "media.host.prepare",
            &serde_json::to_string(&HostPrepareRequest {
                schema_version: SchemaVersion,
                session_id: descriptor.id,
                generation: descriptor.generation,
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
    fixture::wait(|| cm.received_offer().is_ok());
    let offer = cm.received_offer().unwrap();
    assert_eq!(offer.session_id, client.lease().descriptor().id);
    assert_eq!(
        fixture::snapshot(&hm, &a).route.unwrap().kind,
        RouteKind::Tailnet
    );
    let backend = Arc::new(Client {
        control: cm.pairing_control(),
        done: AtomicBool::new(false),
    });
    cm.configure(MediaAdapters {
        client: Some(backend.clone()),
        route: Some(Arc::new(fixture::Route::default())),
        route_kinds: vec![RouteKind::Tailnet],
        ..Default::default()
    })
    .unwrap();
    let c = fixture::client_start(&cm, client.lease().descriptor()).unwrap();
    fixture::wait(|| backend.done.load(Ordering::Acquire) && completed.load(Ordering::Acquire));
    assert_eq!(fixture::snapshot(&cm, &c).statistics.frames_presented, 0);
    assert_eq!(
        fixture::snapshot(&cm, &c).route.unwrap().kind,
        RouteKind::Tailnet
    );
    client.cancel();
    fixture::wait(|| {
        fixture::snapshot(&hm, &a).phase == MediaPhase::Closed
            && fixture::snapshot(&cm, &c).phase == MediaPhase::Closed
    });
    assert!(cm.received_offer().is_err());
    hm.shutdown().unwrap();
    cm.shutdown().unwrap();
}
