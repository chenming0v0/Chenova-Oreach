// SPDX-License-Identifier: AGPL-3.0-only
#[cfg(not(windows))]
fn main() {
    panic!("需要 Windows 交互桌面云端 runner");
}

#[cfg(windows)]
mod app {
    use futures_executor::block_on;
    use oreach_host_windows::*;
    use oreach_media_api::*;
    use serde_json::{json, Value};
    use std::{
        io::{self, BufRead, Write},
        num::NonZeroU64,
        path::PathBuf,
        sync::{
            atomic::{AtomicBool, Ordering},
            Arc, Mutex,
        },
        thread,
        time::{Duration, Instant},
    };

    struct Guard(AtomicBool);
    impl Cancellation for Guard {
        fn cancel(&self) {
            self.0.store(true, Ordering::Release);
        }
        fn is_cancelled(&self) -> bool {
            self.0.load(Ordering::Acquire)
        }
    }
    impl LeaseGuard for Guard {
        fn validate(&self, _: &LeaseDescriptor) -> MediaResult<()> {
            if self.is_cancelled() {
                Err(error(MediaErrorCode::Unauthorized, "云端测试租约已撤销"))
            } else {
                Ok(())
            }
        }
    }
    struct Resource(AtomicBool);
    impl Cancellation for Resource {
        fn cancel(&self) {
            self.0.store(true, Ordering::Release);
        }
        fn is_cancelled(&self) -> bool {
            self.0.load(Ordering::Acquire)
        }
    }
    impl RouteResource for Resource {
        fn validate(&self, _: &RouteDescriptor) -> MediaResult<()> {
            if self.is_cancelled() {
                Err(error(MediaErrorCode::TransportClosed, "测试直连已关闭"))
            } else {
                Ok(())
            }
        }
    }
    struct Routes;
    impl GameStreamRoute for Routes {
        fn open(
            &self,
            _: Arc<SessionLease>,
            _: RouteOpenRequest,
            _: OperationContext,
        ) -> MediaFuture<'_, Arc<RouteLease>> {
            unreachable!()
        }
        fn close(&self, route: Arc<RouteLease>) -> MediaFuture<'_, ()> {
            route.cancel();
            Box::pin(async { Ok(()) })
        }
    }
    struct Events(Arc<Mutex<()>>);
    impl BackendEvents for Events {
        fn emit(&self, context: &MediaContext, event: BackendEvent) {
            let payload = match event {
                BackendEvent::HostActive => json!({"event":"host_active"}),
                BackendEvent::PairingSubmitted { attempt_id } => {
                    json!({"event":"pairing_submitted","attempt_id":attempt_id})
                }
                BackendEvent::PairingVerified { attempt_id, result } => {
                    json!({"event":"pairing_verified","attempt_id":attempt_id,"success":result.is_ok(),"error":result.err()})
                }
                BackendEvent::Error(error) => json!({"event":"error","error":error}),
                BackendEvent::StopRequested(reason) => {
                    json!({"event":"stop_requested","reason":reason})
                }
                _ => return,
            };
            let _lock = self.0.lock().unwrap();
            println!("{}", json!({"context":context,"payload":payload}));
            let _ = io::stdout().flush();
        }
    }
    fn error(code: MediaErrorCode, detail: &str) -> MediaError {
        MediaError {
            code,
            stage: MediaStage::Request,
            detail: detail.into(),
            retryable: false,
            upstream_code: None,
        }
    }
    fn nz(value: u64) -> NonZeroU64 {
        NonZeroU64::new(value).unwrap()
    }
    fn send(output: &Mutex<()>, value: Value) {
        let _lock = output.lock().unwrap();
        println!("{value}");
        io::stdout().flush().unwrap();
    }
    pub fn run() -> Result<(), Box<dyn std::error::Error>> {
        // 本地直连 harness 只用于隔离 OS host；正式认证与 QUIC 由整合 E2E 使用真实租约。
        let args: Vec<_> = std::env::args_os().collect();
        if args.len() != 4 {
            return Err("usage: windows-host-harness INSTALL_ROOT DATA_ROOT BASE_PORT".into());
        }
        let base: u16 = args[3].to_string_lossy().parse()?;
        let output = Arc::new(Mutex::new(()));
        let events = Arc::new(Events(output.clone()));
        let context = MediaContext {
            media_id: MediaSessionId(nz(1)),
            wire_media_id: WireMediaId(nz(2)),
            session_id: "local-os-harness".into(),
            generation: Generation(nz(1)),
        };
        let guard = Arc::new(Guard(AtomicBool::new(false)));
        let lease = Arc::new(SessionLease::from_authenticated(
            LeaseDescriptor {
                id: context.session_id.clone(),
                peer_device_id: "local-harness-client".into(),
                generation: context.generation,
            },
            guard.clone(),
        )?);
        let host = Arc::new(WindowsHost::new(
            HostPaths::new(&PathBuf::from(&args[1]), &PathBuf::from(&args[2]))?,
            Arc::new(Routes),
        )?);
        let mut jobs = Vec::new();
        let stream_permits = Arc::new(Mutex::new(
            std::collections::HashMap::<String, StreamPermit>::new(),
        ));
        let operation = |id| OperationContext {
            operation_id: OperationId(nz(id)),
            cancellation: Arc::new(Guard(AtomicBool::new(false))),
            events: events.clone(),
        };
        send(
            &output,
            json!({"event":"harness_ready","pid":std::process::id(),"scope":"local_os_host","displays":enumerate_displays()?.iter().map(|d| &d.info).collect::<Vec<_>>()}),
        );
        for line in io::stdin().lock().lines() {
            let line = zeroize::Zeroizing::new(line?);
            let mut value: Value = serde_json::from_str(&line)?;
            let command = value["command"].as_str().unwrap_or("").to_owned();
            let id = value["request_id"].as_u64().unwrap_or(1);
            let result: MediaResult<Value> = match command.as_str() {
                "prepare" => {
                    let display = value["display_id"]
                        .as_str()
                        .map(str::to_owned)
                        .unwrap_or_else(|| {
                            enumerate_displays().unwrap()[0].info.display_id.clone()
                        });
                    let request = HostPrepare {
                        context: context.clone(),
                        lease: lease.clone(),
                        endpoint: LocalGameStreamEndpoint::from_base(
                            "127.0.0.1".parse().unwrap(),
                            base,
                        )?,
                        options: HostOptions {
                            display_id: display,
                            capture_id: None,
                            audio: AudioMode::Muted,
                            allow_input: true,
                        },
                    };
                    let host = host.clone();
                    let output = output.clone();
                    let op = operation(id);
                    let (reserved, reservation) = std::sync::mpsc::channel();
                    jobs.push(thread::spawn(move || {
                        let future = host.prepare(request, op);
                        let _ = reserved.send(());
                        let result = block_on(future);
                        send(&output, json!({"request_id":id,"result":result.as_ref().ok(),"error":result.err()}));
                    }));
                    reservation
                        .recv()
                        .map_err(|_| "prepare reservation failed")?;
                    Ok(json!({"accepted":true}))
                }
                "bind_local" => {
                    let ready = host
                        .prepared()
                        .ok_or_else(|| error(MediaErrorCode::InvalidState, "尚未 ready"))?;
                    let route = Arc::new(RouteLease::new(
                        RouteDescriptor {
                            schema_version: SchemaVersion,
                            route_id: RouteId(nz(id)),
                            context: context.clone(),
                            kind: RouteKind::Quic,
                            endpoint: ready.endpoint,
                            max_datagram_size: Some(1200),
                        },
                        Arc::new(Resource(AtomicBool::new(false))),
                    )?);
                    host.bind_route(&context, route)
                        .map(|_| json!({"bound":"local_test_only"}))
                }
                "arm" => {
                    let attempt_id = value["attempt_id"].as_str().unwrap_or("").to_owned();
                    let request: PairPrepare = serde_json::from_value(value["request"].take())?;
                    block_on(host.arm_pairing(
                        lease.clone(),
                        AttemptKey {
                            media_id: context.media_id,
                            generation: context.generation,
                            attempt_id,
                        },
                        request,
                        operation(id),
                    ))
                    .map(|_| json!({"armed":true}))
                }
                "pin" => {
                    let request: PairingPin = serde_json::from_value(value["request"].take())?;
                    let host = host.clone();
                    let lease = lease.clone();
                    let output = output.clone();
                    let op = operation(id);
                    jobs.push(thread::spawn(move || {
                        let result = block_on(host.submit_pairing_pin(lease, request, op));
                        send(&output, json!({"request_id":id,"submitted":result.is_ok(),"error":result.err()}));
                    }));
                    Ok(json!({"accepted":true}))
                }
                "completed" => {
                    let message: PairingMessage = serde_json::from_value(value["message"].take())?;
                    block_on(host.pairing_completed(lease.clone(), message))
                        .map(|_| json!({"recorded":true}))
                }
                "cancel_pairing" => host
                    .cancel_pairing(&AttemptKey {
                        media_id: context.media_id,
                        generation: context.generation,
                        attempt_id: value["attempt_id"].as_str().unwrap_or("").into(),
                    })
                    .map(|_| json!({"cancelled":true})),
                "interrupt" => {
                    host.interrupt(&context);
                    Ok(json!({"interrupted":true}))
                }
                "revoke" => {
                    guard.cancel();
                    Ok(json!({"revoked":true}))
                }
                "validate_options" => {
                    let ready = host
                        .prepared()
                        .ok_or_else(|| error(MediaErrorCode::InvalidState, "尚未 ready"))?;
                    let request = ClientStartRequest {
                        schema_version: SchemaVersion,
                        session_id: context.session_id.clone(),
                        generation: context.generation,
                        offer: ready.offer,
                        surface_id: SurfaceId(nz(1)),
                        options: serde_json::from_value(value["options"].take())?,
                    };
                    request
                        .validate_for(&lease)
                        .map(|_| json!({"supported":true}))
                }
                "stream_prepare" => {
                    let request_id = StreamRequestId::new(
                        value["stream_request_id"].as_str().unwrap_or("").into(),
                    )?;
                    let request = StreamPrepare {
                        key: StreamKey {
                            context: context.clone(),
                            request_id: Some(request_id.clone()),
                            revision: serde_json::from_value(value["to_stream_revision"].clone())?,
                        },
                        from_revision: serde_json::from_value(
                            value["from_stream_revision"].clone(),
                        )?,
                        options: serde_json::from_value(value["options"].clone())?,
                        display_id: None,
                    };
                    let host = host.clone();
                    let lease = lease.clone();
                    let output = output.clone();
                    let permits = stream_permits.clone();
                    let op = operation(id);
                    jobs.push(thread::spawn(move || {
                        let result = block_on(HostStreamControl::prepare(host.as_ref(), lease, request, op));
                        let payload = result.as_ref().ok().map(|permit| {
                            permits.lock().unwrap().insert(request_id.to_string(), permit.clone());
                            json!({"permit_id":permit.permit_id,"old_session_serial":permit.old_session_serial,
                                "stream_revision":permit.key.revision})
                        });
                        send(&output, json!({"request_id":id,"result":payload,"error":result.err()}));
                    }));
                    Ok(json!({"accepted":true}))
                }
                "stream_drain" | "stream_abort" | "stream_finish" | "stream_observe" => {
                    let key = value["stream_request_id"].as_str().unwrap_or("");
                    let permit = stream_permits
                        .lock()
                        .unwrap()
                        .get(key)
                        .cloned()
                        .ok_or_else(|| error(MediaErrorCode::InvalidState, "没有对应流许可"))?;
                    if command == "stream_observe" {
                        HostStreamControl::observe(host.as_ref(), &permit)
                            .map(|value| json!({"observation":value.map(|v| v.host)}))
                    } else {
                        let host = host.clone();
                        let output = output.clone();
                        let op = operation(id);
                        jobs.push(thread::spawn(move || {
                            let result = match command.as_str() {
                                "stream_drain" => block_on(host.drain_and_arm(permit, op)).map(|proof|
                                    json!({"old_host_joined":true,"old_session_serial":proof.permit().old_session_serial})),
                                "stream_abort" => block_on(host.abort_prepare(permit)).map(|usable| json!({"old_stream_usable":usable})),
                                _ => block_on(host.finish(permit)).map(|_| json!({"finished":true})),
                            };
                            send(&output, json!({"request_id":id,"result":result.as_ref().ok(),"error":result.err()}));
                        }));
                        Ok(json!({"accepted":true}))
                    }
                }
                "snapshot" => {
                    Ok(json!({"prepared":host.prepared(), "diagnostics":host.diagnostics()}))
                }
                "wait_ready" => {
                    let end = Instant::now() + Duration::from_secs(35);
                    while host.prepared().is_none() && Instant::now() < end {
                        thread::sleep(Duration::from_millis(50));
                    }
                    host.prepared()
                        .map(|p| json!({"prepared":p}))
                        .ok_or_else(|| error(MediaErrorCode::Timeout, "host 未恢复"))
                }
                "stop" => block_on(host.stop(context.clone(), StopReason::User))
                    .map(|_| json!({"closed":true})),
                "crash" => {
                    std::process::abort();
                }
                "exit" => break,
                _ => Err(error(MediaErrorCode::InvalidInput, "未知 harness 命令")),
            };
            send(
                &output,
                json!({"request_id":id,"result":result.as_ref().ok(),"error":result.err()}),
            );
        }
        block_on(host.stop(context, StopReason::Shutdown))?;
        for job in jobs {
            job.join().map_err(|_| "harness worker panic")?;
        }
        Ok(())
    }
}
#[cfg(windows)]
fn main() {
    if let Err(error) = app::run() {
        eprintln!("Windows host harness failed: {error}");
        std::process::exit(1);
    }
}
