// SPDX-License-Identifier: AGPL-3.0-only
#![allow(dead_code)]
use crate::support::*;
use oreach_core::media::*;
use oreach_media_api::*;
use std::sync::{
    atomic::{AtomicBool, AtomicUsize, Ordering},
    Arc, Mutex, MutexGuard, PoisonError,
};
use std::time::Duration;

// 媒体客户端在进程内只允许一个活动实例；夹具从构造到析构全程持锁，
// 使同一测试进程内的客户端生命周期串行执行。
static CLIENT_FIXTURE_LOCK: Mutex<()> = Mutex::new(());

pub fn client_fixture_lock() -> MutexGuard<'static, ()> {
    // 忽略毒化：某个用例失败后，其余用例仍按各自的结果执行。
    CLIENT_FIXTURE_LOCK
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
}

#[derive(Default)]
pub struct Probe {
    pub trace: Mutex<Vec<&'static str>>,
    pub block: AtomicUsize,
    pub reached: AtomicUsize,
    pub release: AtomicBool,
    pub hold_join: AtomicBool,
    pub hold_abort: AtomicBool,
    pub host_events: Mutex<Option<(MediaContext, Arc<dyn BackendEvents>)>>,
    pub reject: AtomicBool,
    pub fail_restart: AtomicBool,
    pub missing: AtomicUsize,
    pub mtu_failure: AtomicUsize,
    pub reads: AtomicUsize,
    pub decoder_serial: AtomicUsize,
    pub starts: AtomicUsize,
    pub ticket: Mutex<Option<ObservationTicket>>,
    pub bound: Mutex<Option<ObservationTicket>>,
    pub permit: Mutex<Option<StreamPermit>>,
    pub signal: Mutex<Option<Arc<dyn Cancellation>>>,
    pub host_receipt: Mutex<Option<HostStreamReceiptV2>>,
}
impl Probe {
    pub fn log(&self, event: &'static str) {
        self.trace.lock().unwrap().push(event);
    }
    pub async fn pause(&self, stage: usize, cancelled: impl Fn() -> bool) {
        if self.block.load(Ordering::SeqCst) != stage {
            return;
        }
        self.reached.store(stage, Ordering::SeqCst);
        while !self.release.load(Ordering::SeqCst)
            && (self.hold_join.load(Ordering::SeqCst) || !cancelled())
        {
            tokio::time::sleep(Duration::from_millis(2)).await;
        }
    }
}
pub struct Streams {
    pub probe: Arc<Probe>,
    pub ordinary: Client,
    pub callbacks: Mutex<Vec<(MediaContext, Arc<dyn BackendEvents>)>>,
    pub lease: Mutex<Option<Arc<SessionLease>>>,
    pub stops: AtomicUsize,
    pub operations: Mutex<Vec<OperationId>>,
}
impl Streams {
    pub fn emit_old(&self, event: BackendEvent) {
        let (context, events) = self.callbacks.lock().unwrap()[0].clone();
        events.emit(&context, event);
    }
    fn started(
        &self,
        request: ClientStart,
        operation: OperationContext,
    ) -> MediaResult<MediaSessionId> {
        request.validate()?;
        let mut operations = self.operations.lock().unwrap();
        assert!(!operations.contains(&operation.operation_id));
        operations.push(operation.operation_id);
        drop(operations);
        *self.lease.lock().unwrap() = Some(request.lease.clone());
        self.callbacks
            .lock()
            .unwrap()
            .push((request.context.clone(), operation.events.clone()));
        *self.probe.bound.lock().unwrap() = self.probe.ticket.lock().unwrap().clone();
        self.probe.starts.fetch_add(1, Ordering::SeqCst);
        operation
            .events
            .emit(&request.context, BackendEvent::ConnectionStarted);
        operation.events.emit(
            &request.context,
            BackendEvent::FrameDecoded {
                frame_index: 1,
                pts_us: 10,
            },
        );
        operation.events.emit(
            &request.context,
            BackendEvent::FramePresented {
                frame_index: 1,
                pts_us: 10,
                monotonic_us: 100,
            },
        );
        Ok(request.context.media_id)
    }
}
impl ClientBackend for Streams {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn start(
        &self,
        request: ClientStart,
        operation: OperationContext,
    ) -> MediaFuture<'_, MediaSessionId> {
        Box::pin(async move {
            self.probe.log("initial_start");
            self.started(request, operation)
        })
    }
    fn input(&self, request: &InputBatchRequest) -> MediaResult<InputAccepted> {
        self.probe.log("release_all");
        self.ordinary.input(request)
    }
    fn interrupt(&self, _: &MediaContext) {
        self.probe.log("client_interrupt");
    }
    fn stop(&self, _: MediaContext, _: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            self.probe
                .pause(2, || {
                    self.lease
                        .lock()
                        .unwrap()
                        .as_ref()
                        .is_some_and(|l| l.is_cancelled())
                })
                .await;
            self.probe.log("client_joined");
            self.stops.fetch_add(1, Ordering::SeqCst);
            Ok(())
        })
    }
}
impl ClientStreamControl for Streams {
    fn supported(&self) -> bool {
        true
    }
    fn restart(
        &self,
        request: ClientStart,
        key: StreamKey,
        operation: OperationContext,
    ) -> MediaFuture<'_, MediaSessionId> {
        Box::pin(async move {
            self.probe
                .pause(6, || operation.cancellation.is_cancelled())
                .await;
            if operation.cancellation.is_cancelled() {
                return Err(err(MediaErrorCode::Cancelled));
            }
            if self.probe.fail_restart.load(Ordering::SeqCst) {
                return Err(err(MediaErrorCode::PairingFailed));
            }
            assert_eq!(request.context, key.context);
            assert!(self.stops.load(Ordering::SeqCst) > 0);
            self.probe.log("restart");
            self.started(request, operation)
        })
    }
}
pub struct Observer(pub Arc<Probe>);
impl ClientStreamObservation for Observer {
    fn supported(&self) -> bool {
        true
    }
    fn arm(&self, key: StreamKey) -> MediaResult<ObservationTicket> {
        self.0.log("arm_observer");
        let ticket = ObservationTicket::reserved(key.clone(), key.revision);
        *self.0.ticket.lock().unwrap() = Some(ticket.clone());
        Ok(ticket)
    }
    fn read(&self, ticket: &ObservationTicket) -> MediaResult<Option<DecoderObservation>> {
        self.0.reads.fetch_add(1, Ordering::SeqCst);
        if ticket.key().revision.get() == 1 && self.0.block.load(Ordering::SeqCst) == 9 {
            self.0.reached.store(9, Ordering::SeqCst);
            while !self.0.release.load(Ordering::SeqCst)
                && !self
                    .0
                    .signal
                    .lock()
                    .unwrap()
                    .as_ref()
                    .is_some_and(|s| s.is_cancelled())
            {
                std::thread::sleep(Duration::from_millis(2));
            }
        }
        if self.0.bound.lock().unwrap().as_ref() != Some(ticket) {
            return Ok(None);
        }
        if ticket.key().revision.get() > 1 && self.0.missing.load(Ordering::SeqCst) & 2 != 0 {
            return Ok(None);
        }
        let serial = ticket.key().revision;
        let decoder_serial = nz(self.0.decoder_serial.load(Ordering::SeqCst).max(1) as u64);
        Ok(Some(DecoderObservation {
            ticket: ticket.clone(),
            decoder: DecoderOutputV2 {
                source: DecoderOutputSourceV2::AvcodecReceiveFrame,
                sink_instance: serial,
                decoder_serial,
                frame_index: 1,
                pts_us: 10,
                coded_width: 1280,
                coded_height: 720,
                visible_width: 1280,
                visible_height: 720,
                implementation: "受控实际输出夹具".into(),
            },
            first_presented: if self.0.missing.load(Ordering::SeqCst) & 4 == 0 {
                Some(FirstPresentedV2 {
                    sink_instance: serial,
                    decoder_serial,
                    frame_index: 1,
                    pts_us: 10,
                    monotonic_us: 100,
                })
            } else {
                None
            },
        }))
    }
    fn retire(&self, ticket: ObservationTicket) -> MediaResult<()> {
        assert_eq!(self.0.ticket.lock().unwrap().as_ref(), Some(&ticket));
        self.0.log("retire_observer");
        self.0.ticket.lock().unwrap().take();
        self.0.bound.lock().unwrap().take();
        Ok(())
    }
}
pub struct EpochRoute {
    pub base: Route,
    pub probe: Arc<Probe>,
    pub host: bool,
    pub opens: AtomicUsize,
    pub epoch: AtomicUsize,
}
impl GameStreamRoute for EpochRoute {
    fn open(
        &self,
        lease: Arc<SessionLease>,
        request: RouteOpenRequest,
        op: OperationContext,
    ) -> MediaFuture<'_, Arc<RouteLease>> {
        self.opens.fetch_add(1, Ordering::SeqCst);
        self.epoch.store(1, Ordering::SeqCst);
        self.base.open(lease, request, op)
    }
    fn close(&self, route: Arc<RouteLease>) -> MediaFuture<'_, ()> {
        self.base.close(route)
    }
}
impl RouteStreamControl for EpochRoute {
    fn supported(&self, _: &RouteLease) -> bool {
        true
    }
    fn quiesce(
        &self,
        route: Arc<RouteLease>,
        from: StreamRevision,
    ) -> MediaFuture<'_, RouteQuiescent> {
        Box::pin(async move {
            if !self.host {
                self.probe.pause(3, || route.validate().is_err()).await;
            }
            route.validate()?;
            assert_eq!(self.epoch.load(Ordering::SeqCst), from.get() as usize);
            self.probe.log(if self.host {
                "host_quiesce"
            } else {
                "client_quiesce"
            });
            RouteQuiescent::after_join(route, from)
        })
    }
    fn activate(
        &self,
        route: Arc<RouteLease>,
        proof: RouteQuiescent,
        key: StreamKey,
    ) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            if !self.host {
                self.probe.pause(5, || route.validate().is_err()).await;
            }
            proof.consume_for(&route, &key)?;
            self.probe.log(if self.host {
                "host_activate"
            } else {
                "client_activate"
            });
            self.epoch
                .store(key.revision.get() as usize, Ordering::SeqCst);
            Ok(())
        })
    }
}
pub struct Host {
    pub probe: Arc<Probe>,
    pub stopped: AtomicUsize,
}
impl HostBackend for Host {
    fn capabilities(&self) -> RoleCapabilities {
        caps()
    }
    fn prepare(&self, request: HostPrepare, op: OperationContext) -> MediaFuture<'_, HostPrepared> {
        Box::pin(async move {
            *self.probe.host_events.lock().unwrap() =
                Some((request.context.clone(), op.events.clone()));
            op.events.emit(&request.context, BackendEvent::HostActive);
            ReadyHost.prepare(request, op).await
        })
    }
    fn arm_pairing(
        &self,
        lease: Arc<SessionLease>,
        key: AttemptKey,
        request: PairPrepare,
        op: OperationContext,
    ) -> MediaFuture<'_, ()> {
        ReadyHost.arm_pairing(lease, key, request, op)
    }
    fn submit_pairing_pin(
        &self,
        lease: Arc<SessionLease>,
        pin: PairingPin,
        op: OperationContext,
    ) -> MediaFuture<'_, ()> {
        ReadyHost.submit_pairing_pin(lease, pin, op)
    }
    fn cancel_pairing(&self, _: &AttemptKey) -> MediaResult<()> {
        Ok(())
    }
    fn interrupt(&self, _: &MediaContext) {
        self.probe.log("host_interrupt");
    }
    fn stop(&self, _: MediaContext, _: StopReason) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            self.stopped.fetch_add(1, Ordering::SeqCst);
            Ok(())
        })
    }
}
impl HostStreamControl for Host {
    fn supported(&self) -> bool {
        true
    }
    fn prepare(
        &self,
        lease: Arc<SessionLease>,
        request: StreamPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, StreamPermit> {
        Box::pin(async move {
            self.probe.log("prepare");
            *self.probe.signal.lock().unwrap() = Some(operation.cancellation.clone());
            self.probe
                .pause(1, || operation.cancellation.is_cancelled())
                .await;
            lease.validate()?;
            if self.probe.reject.load(Ordering::SeqCst) {
                return Err(err(MediaErrorCode::Unsupported));
            }
            let permit = StreamPermit {
                key: request.key.clone(),
                permit_id: StreamRequestId::new(format!("{:032x}", request.key.revision.get()))
                    .unwrap(),
                old_session_serial: request.from_revision,
            };
            *self.probe.permit.lock().unwrap() = Some(permit.clone());
            // 独立的受控观察夹具：生产回执不使用请求生成值。
            let (budget, normalized) = match request.options.bitrate_kbps {
                14000 => (14000, 11800),
                8000 => (8000, 6400),
                _ => return Err(err(MediaErrorCode::Unsupported)),
            };
            *self.probe.host_receipt.lock().unwrap() = Some(HostStreamReceiptV2 {
                source: HostStreamSourceV2::SunshineEncoderSession,
                process_instance: StreamRequestId::new("b".repeat(32)).unwrap(),
                session_serial: request.key.revision,
                config_revision: request.key.revision,
                probe_round: Some(request.key.revision.get()),
                encoder: "mock_encoder".into(),
                backend: "software".into(),
                rtsp_budget_kbps: budget,
                rtsp_encoder_bitrate_kbps: normalized,
                accepted: EncoderAcceptedV2 {
                    width: 1280,
                    height: 720,
                    fps: 30,
                    encoder_bitrate_bps: u64::from(normalized) * 1000,
                },
                actual: EncoderActualV2 {
                    width: Some(1280),
                    height: Some(720),
                    fps_num: Some(30),
                    fps_den: Some(1),
                    encoder_bitrate_bps: Some(u64::from(normalized) * 1000),
                },
                first_idr_pts_us: None,
            });
            Ok(permit)
        })
    }
    fn drain_and_arm(
        &self,
        permit: StreamPermit,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostQuiescent> {
        Box::pin(async move {
            self.probe
                .pause(4, || operation.cancellation.is_cancelled())
                .await;
            if operation.cancellation.is_cancelled() {
                return Err(err(MediaErrorCode::Cancelled));
            }
            self.probe.log("host_joined");
            Ok(HostQuiescent::after_join(permit))
        })
    }
    fn observe(&self, permit: &StreamPermit) -> MediaResult<Option<HostStreamObservation>> {
        if self.probe.missing.load(Ordering::SeqCst) & 1 != 0 {
            return Ok(None);
        }
        Ok(self
            .probe
            .host_receipt
            .lock()
            .unwrap()
            .clone()
            .map(|host| HostStreamObservation {
                permit: permit.clone(),
                host,
            }))
    }
    fn abort_prepare(&self, _: StreamPermit) -> MediaFuture<'_, bool> {
        Box::pin(async move {
            self.probe.log("abort_prepare");
            while self.probe.hold_abort.load(Ordering::SeqCst)
                && !self.probe.release.load(Ordering::SeqCst)
            {
                tokio::time::sleep(Duration::from_millis(2)).await;
            }
            Ok(true)
        })
    }
    fn finish(&self, _: StreamPermit) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            self.probe
                .pause(8, || {
                    self.probe
                        .signal
                        .lock()
                        .unwrap()
                        .as_ref()
                        .is_some_and(|s| s.is_cancelled())
                })
                .await;
            if self
                .probe
                .signal
                .lock()
                .unwrap()
                .as_ref()
                .is_some_and(|s| s.is_cancelled())
            {
                return Err(err(MediaErrorCode::Cancelled));
            }
            self.probe.log("host_finish");
            Ok(())
        })
    }
}
pub struct Fixture {
    pub client: MediaManager,
    pub host: MediaManager,
    pub accepted: OperationAccepted,
    pub host_accepted: OperationAccepted,
    pub descriptor: LeaseDescriptor,
    pub streams: Arc<Streams>,
    pub probe: Arc<Probe>,
    pub client_route: Arc<EpochRoute>,
    pub host_route: Arc<EpochRoute>,
    pub platform: Arc<Platform>,
    pub host_platform: Arc<Platform>,
    pub transports: (RouteTransport, RouteTransport),
    _client_fixture: MutexGuard<'static, ()>,
}
impl Fixture {
    pub fn new() -> Self {
        let client_fixture = client_fixture_lock();
        cloud();
        let (host_approved, client_approved) = approved_pair();
        let descriptor = client_approved.descriptor().clone();
        let platform = Platform::new();
        let host_platform = Platform::new();
        let client = MediaManager::new(platform.clone());
        let host = MediaManager::new(host_platform.clone());
        let transports = (
            host.authorize(host_approved).unwrap(),
            client.authorize(client_approved).unwrap(),
        );
        assert_eq!(
            transports.0.media_control_profile(),
            StreamControlProfile::StreamV2
        );
        let probe = Arc::new(Probe::default());
        let streams = Arc::new(Streams {
            probe: probe.clone(),
            ordinary: Client::default(),
            callbacks: Mutex::new(vec![]),
            lease: Mutex::new(None),
            stops: AtomicUsize::new(0),
            operations: Mutex::new(vec![]),
        });
        let backend = Arc::new(Host {
            probe: probe.clone(),
            stopped: AtomicUsize::new(0),
        });
        let client_route = Arc::new(EpochRoute {
            base: Route::default(),
            probe: probe.clone(),
            host: false,
            opens: AtomicUsize::new(0),
            epoch: AtomicUsize::new(0),
        });
        let host_route = Arc::new(EpochRoute {
            base: Route::default(),
            probe: probe.clone(),
            host: true,
            opens: AtomicUsize::new(0),
            epoch: AtomicUsize::new(0),
        });
        host.configure(MediaAdapters {
            host: Some(backend.clone()),
            route: Some(host_route.clone()),
            host_base_port: Some(47989),
            route_kinds: vec![RouteKind::Quic],
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(|_, r| r.validate()),
                pairing_completed: Arc::new(|_, _| Box::pin(async { Ok(()) })),
            })),
            ..Default::default()
        })
        .unwrap();
        host.configure_stream_v2(StreamAdaptersV2 {
            host: Some(backend),
            route: Some(host_route.clone()),
            ..Default::default()
        })
        .unwrap();
        client
            .configure(MediaAdapters {
                client: Some(streams.clone()),
                route: Some(client_route.clone()),
                route_kinds: vec![RouteKind::Quic],
                ..Default::default()
            })
            .unwrap();
        client
            .configure_stream_v2(StreamAdaptersV2 {
                client: Some(streams.clone()),
                route: Some(client_route.clone()),
                observation: Some(Arc::new(Observer(probe.clone()))),
                ..Default::default()
            })
            .unwrap();
        let host_path = probe.clone();
        host.configure_stream_route_validation(Arc::new(move |r| {
            if host_path.mtu_failure.load(Ordering::SeqCst) == 2 {
                return Err(err(MediaErrorCode::MtuUnsupported));
            }
            r.validate()
        }))
        .unwrap();
        let client_path = probe.clone();
        client
            .configure_stream_route_validation(Arc::new(move |r| {
                if client_path.mtu_failure.load(Ordering::SeqCst) == 1 {
                    return Err(err(MediaErrorCode::MtuUnsupported));
                }
                r.validate()
            }))
            .unwrap();
        let host_accepted = serde_json::from_str(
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
        let accepted = serde_json::from_str(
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
        let value = Self {
            client,
            host,
            accepted,
            host_accepted,
            descriptor,
            streams,
            probe,
            client_route,
            host_route,
            platform,
            host_platform,
            transports,
            _client_fixture: client_fixture,
        };
        wait(|| {
            snapshot(&value.client, &value.accepted).phase == MediaPhase::Streaming
                && value.status(None).capability.can_change_current
        });
        value
    }
    pub fn request(&self, id: u64, from: u64, bitrate: u32) -> StreamChangeRequestV2 {
        StreamChangeRequestV2 {
            schema_version: StreamSchemaVersion,
            session_id: self.descriptor.id.clone(),
            target: target(&self.accepted),
            request_id: StreamRequestId::new(format!("{id:032x}")).unwrap(),
            expected_stream_revision: nz(from),
            options: options(bitrate),
        }
    }
    pub fn change(&self, request: &StreamChangeRequestV2) -> StreamStatusV2 {
        serde_json::from_str(
            &self
                .client
                .request(
                    "media.stream.change",
                    &serde_json::to_string(request).unwrap(),
                )
                .unwrap(),
        )
        .unwrap()
    }
    pub fn status(&self, id: Option<StreamRequestId>) -> StreamStatusV2 {
        serde_json::from_str(
            &self
                .client
                .request(
                    "media.stream.status",
                    &serde_json::to_string(&StreamStatusRequestV2 {
                        schema_version: StreamSchemaVersion,
                        session_id: self.descriptor.id.clone(),
                        target: target(&self.accepted),
                        request_id: id,
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap()
    }
    pub fn stop(&self) {
        self.client
            .request(
                "media.stop",
                &serde_json::to_string(&target(&self.accepted)).unwrap(),
            )
            .unwrap();
        wait(|| snapshot(&self.client, &self.accepted).phase == MediaPhase::Closed);
        self.client.shutdown().unwrap();
        self.host.shutdown().unwrap();
    }
}
pub fn options(bitrate_kbps: u32) -> StreamOptions {
    StreamOptions {
        width: 1280,
        height: 720,
        fps: 30,
        bitrate_kbps,
        codec: VideoCodec::H264,
        bit_depth: 8,
        hdr: false,
        audio: AudioMode::Muted,
        packet_size: 1024,
    }
}
