// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::{Running, StartSpec},
};
use oreach_media_api::*;
use std::{
    sync::{atomic::Ordering, mpsc, Arc},
    time::Duration,
};

pub(crate) fn run(
    run: Arc<Running>,
    spec: StartSpec,
    events: mpsc::Receiver<super::stream_events::CallbackEnvelope>,
) {
    let runtime = match tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
    {
        Ok(rt) => rt,
        Err(_) => {
            let error = failure(
                MediaErrorCode::Io,
                MediaStage::Request,
                "媒体运行时初始化失败",
            );
            let id = run.state.lock().unwrap().snapshot.operation.operation_id;
            run.complete(id, Err(error.clone()));
            run.error(error);
            if let Err(error) = run.auth.close() {
                run.error(error);
                return;
            }
            let hold = run.state.lock().unwrap().hold.take();
            drop(hold);
            run.phase(MediaPhase::Closed);
            run.publish(MediaEventKind::Closed {
                reason: StopReason::Failed,
            });
            run.finish_slot();
            return;
        }
    };
    runtime.block_on(drive(run, spec, events));
}
async fn drive(
    run: Arc<Running>,
    spec: StartSpec,
    events: mpsc::Receiver<super::stream_events::CallbackEnvelope>,
) {
    let start_id = run.state.lock().unwrap().snapshot.operation.operation_id;
    let initial_phase = run.state.lock().unwrap().snapshot.phase;
    run.publish(MediaEventKind::PhaseChanged {
        phase: initial_phase,
    });
    let start_run = run.clone();
    let mut starting = Some(tokio::spawn(async move {
        start(start_run, spec, start_id).await
    }));
    let mut pairing: Vec<tokio::task::JoinHandle<MediaResult<()>>> = Vec::new();
    let mut stop_seen = 0;
    let mut replay_job: Option<tokio::task::JoinHandle<MediaResult<()>>> = None;
    let mut stream_job: Option<(Option<usize>, tokio::task::JoinHandle<MediaResult<()>>)> = None;
    loop {
        let terminal = run.terminal.lock().unwrap().take();
        if let Some(event) = terminal {
            run.callback(event);
        }
        let terminal = run.stream_terminal.lock().unwrap().take();
        if let Some(event) = terminal {
            run.callback(event);
        }
        while let Ok(event) = events.try_recv() {
            run.callback(event);
        }
        if run.overflow.swap(false, Ordering::AcqRel) {
            run.error(failure(
                MediaErrorCode::QueueFull,
                MediaStage::Request,
                "媒体后台事件队列超限",
            ));
            let _ = run.request_stop(StopReason::Failed);
        }
        if let Err(error) = run.auth.lease.validate() {
            if !run.signal.is_cancelled() {
                session_log::record(
                    "engine",
                    "media.lease_invalid",
                    &format!(
                        "media_id={} code={:?} stage={:?}",
                        run.context.media_id.0, error.code, error.stage
                    ),
                    true,
                );
                let _ = run.request_stop(StopReason::TransportLost);
            }
        }
        let lost = {
            run.state
                .lock()
                .unwrap()
                .hold
                .as_ref()
                .is_some_and(|p| p.validate().is_err())
        };
        if lost && !run.signal.is_cancelled() {
            let _ = run.request_stop(if run.role == MediaRole::Client {
                StopReason::SurfaceLost
            } else {
                StopReason::CaptureRevoked
            });
        }
        if starting.as_ref().is_some_and(|j| j.is_finished()) {
            let result = starting.take().unwrap().await.unwrap_or_else(|_| {
                Err(failure(
                    MediaErrorCode::Internal,
                    MediaStage::Negotiation,
                    "媒体启动任务异常",
                ))
            });
            let (result, emit_error) = {
                let existing = run.state.lock().unwrap().snapshot.error.clone();
                resolve_start_result(result, run.signal.is_cancelled(), existing.as_ref())
            };
            run.complete(start_id, result.clone());
            if let Err(e) = result {
                if emit_error {
                    run.error(e);
                }
                let _ = run.request_stop(StopReason::Failed);
            }
        }
        loop {
            let message = run.auth.incoming.lock().unwrap().try_recv();
            let Ok(message) = message else {
                break;
            };
            match message {
                Ok(message) if !run.signal.is_cancelled() => {
                    // 一个PIN等待、一个完成/取消；不存在无界任务派生。
                    if pairing.len() >= 2 {
                        run.error(failure(
                            MediaErrorCode::QueueFull,
                            MediaStage::Pairing,
                            "配对控制任务超限",
                        ));
                        let _ = run.request_stop(StopReason::Failed);
                        break;
                    }
                    let work = run.clone();
                    pairing.push(tokio::spawn(async move {
                        super::pairing::incoming(work, message).await
                    }));
                }
                Err(e) if !run.signal.is_cancelled() => {
                    run.error(e);
                    let _ = run.request_stop(StopReason::TransportLost);
                }
                _ => {}
            }
        }
        let mut i = 0;
        while i < pairing.len() {
            if pairing[i].is_finished() {
                let job = pairing.swap_remove(i);
                if let Err(e) = job.await.unwrap_or_else(|_| {
                    Err(failure(
                        MediaErrorCode::Internal,
                        MediaStage::Pairing,
                        "配对任务异常",
                    ))
                }) {
                    if !run.signal.is_cancelled() {
                        run.error(e);
                        let _ = run.request_stop(StopReason::Failed);
                    }
                }
            } else {
                i += 1;
            }
        }
        loop {
            let message = run.auth.stream_incoming.lock().unwrap().try_recv();
            let Ok(message) = message else {
                break;
            };
            if message.is_bitrate() {
                super::bitrate::incoming(&run, message).await;
            } else {
                super::stream_host::incoming(&run, message);
            }
        }
        super::stream_job::watchdog(&run);
        if stream_job.as_ref().is_some_and(|(_, j)| j.is_finished()) {
            let (index, job) = stream_job.take().unwrap();
            let result = job.await.unwrap_or_else(|_| {
                Err(failure(
                    MediaErrorCode::Internal,
                    MediaStage::Request,
                    "流交易后台任务异常",
                ))
            });
            if let Some(index) = index {
                super::stream_job::finish(&run, index, result);
            } else if let Err(error) = result {
                run.error(error);
                let _ = run.request_stop(StopReason::TransportLost);
            }
        }
        if stream_job.is_none() && starting.is_none() {
            let active = run.state.lock().unwrap().stream.active;
            if let Some(index) = active {
                if run.signal.is_cancelled() {
                    super::stream_job::finish(
                        &run,
                        index,
                        Err(failure(
                            MediaErrorCode::Cancelled,
                            MediaStage::Stop,
                            "流交易尚未启动即停止",
                        )),
                    );
                } else {
                    let work = run.clone();
                    stream_job = Some((
                        Some(index),
                        tokio::spawn(async move {
                            if work.role == MediaRole::Client {
                                super::stream_client::run(work, index).await
                            } else {
                                super::stream_host::run(work, index).await
                            }
                        }),
                    ));
                }
            }
        }
        // 幂等回复只做有界 wire I/O，不占据正在等待平台 join 的交易任务。
        if replay_job.as_ref().is_some_and(|j| j.is_finished())
            && !matches!(replay_job.take().unwrap().await, Ok(Ok(())))
            && !run.signal.is_cancelled()
        {
            let _ = run.request_stop(StopReason::TransportLost);
        }
        if replay_job.is_none() && !run.signal.is_cancelled() {
            let replay = run.state.lock().unwrap().stream.replay.pop_front();
            if let Some(replay) = replay {
                let work = run.clone();
                replay_job = Some(tokio::spawn(async move {
                    super::stream_job::send(&work, replay).await
                }));
            }
        }
        let epoch = run.stop_epoch.load(Ordering::Acquire);
        // 所有长任务保持被追踪；停止先锁存，后台真正返回后才运行原完整清理。
        if epoch > stop_seen
            && starting.is_none()
            && pairing.is_empty()
            && stream_job.is_none()
            && replay_job.is_none()
        {
            stop_seen = epoch;
            let (op, reason) = run.state.lock().unwrap().stop.unwrap();
            let result = stop(&run, reason).await;
            run.complete(op, result.clone());
            match result {
                Ok(()) => {
                    run.auth.retired.store(true, Ordering::Release);
                    run.auth.guard.cancel();
                    run.auth.wire.cancel();

                    let pending: Vec<_> = run
                        .state
                        .lock()
                        .unwrap()
                        .operations
                        .values()
                        .filter(|o| o.state == OperationState::Pending)
                        .map(|o| o.operation_id)
                        .collect();
                    for id in pending {
                        run.complete(
                            id,
                            Err(failure(
                                MediaErrorCode::Cancelled,
                                MediaStage::Stop,
                                "会话已停止",
                            )),
                        );
                    }
                    run.state.lock().unwrap().stream.closed();
                    run.phase(MediaPhase::Closed);
                    run.publish(MediaEventKind::Closed { reason });
                    run.finish_slot();
                    break;
                }
                Err(e) => run.error(e),
            }
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}
async fn start(run: Arc<Running>, spec: StartSpec, id: OperationId) -> MediaResult<()> {
    run.auth.lease.validate()?;
    let op = OperationContext {
        operation_id: id,
        cancellation: run.signal.clone(),
        events: run.clone(),
    };
    let routes = run.adapters.route.as_ref().ok_or_else(missing)?;
    let (offer, endpoint, client) = match spec {
        StartSpec::Host(options) => {
            let endpoint = LocalGameStreamEndpoint::from_base(
                std::net::Ipv4Addr::LOCALHOST.into(),
                run.adapters.host_base_port.ok_or_else(missing)?,
            )?;
            let prepared = run
                .adapters
                .host
                .as_ref()
                .ok_or_else(missing)?
                .prepare(
                    HostPrepare {
                        context: run.context.clone(),
                        lease: run.auth.lease.clone(),
                        endpoint: endpoint.clone(),
                        options,
                    },
                    op.clone(),
                )
                .await?;
            prepared.offer.validate_for(run.auth.lease.descriptor())?;
            if prepared.context != run.context
                || prepared.endpoint != endpoint
                || prepared.offer.media_id != run.context.wire_media_id
                || prepared.offer.base_port != endpoint.base_port
            {
                return Err(failure(
                    MediaErrorCode::InvalidInput,
                    MediaStage::HostPrepare,
                    "host返回了不匹配的准备结果",
                ));
            }
            (prepared.offer, endpoint, None)
        }
        StartSpec::Client(r) => {
            let endpoint = client_endpoint(r.offer.base_port)?;
            (r.offer.clone(), endpoint, Some(r))
        }
    };
    if run.signal.is_cancelled() {
        return Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Route,
            "路由启动已取消",
        ));
    }
    let route = routes
        .open(
            run.auth.lease.clone(),
            RouteOpenRequest {
                context: run.context.clone(),
                role: run.role,
                kind: run.auth.kind,
                offer: offer.clone(),
                local_endpoint: endpoint,
            },
            op.clone(),
        )
        .await?;
    // 先保存返回资源，再验证；无效后端结果同样需要close/join。
    {
        let mut s = run.state.lock().unwrap();
        s.route = Some(route.clone());
        s.snapshot.route = Some(route.descriptor().clone());
    }
    route.validate()?;
    if route.descriptor().context != run.context
        || route.descriptor().endpoint.base_port != offer.base_port
    {
        return Err(failure(
            MediaErrorCode::InvalidInput,
            MediaStage::Route,
            "路由上下文与媒体请求不符",
        ));
    }
    if run.signal.is_cancelled() {
        route.cancel();
        return Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Route,
            "路由启动已取消",
        ));
    }
    if let Some(r) = client {
        super::stream_features::announce(&run, &route).await?;
        super::stream_client::arm_ticket(&run).await?;
        let client_op = run.stream_operation();
        let id = run
            .adapters
            .client
            .as_ref()
            .ok_or_else(missing)?
            .start(
                ClientStart {
                    context: run.context.clone(),
                    lease: run.auth.lease.clone(),
                    route,
                    offer,
                    options: r.options,
                    surface_id: r.surface_id,
                },
                client_op,
            )
            .await?;
        if id != run.context.media_id {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Negotiation,
                "client返回了错误媒体ID",
            ));
        }
    } else {
        (run.adapters
            .host_hooks
            .as_ref()
            .ok_or_else(missing)?
            .bind_route)(&run.context, route.clone())?;
        let wire = run.auth.wire.clone();
        let remote_offer = offer.clone();
        tokio::task::spawn_blocking(move || wire.send_offer(&remote_offer))
            .await
            .map_err(|_| missing())??;
        super::stream_features::announce(&run, &route).await?;
        run.publish(MediaEventKind::HostReady { offer });
    }
    Ok(())
}
fn client_endpoint(base_port: u16) -> MediaResult<LocalGameStreamEndpoint> {
    // Windows 控制端独占另一 loopback 地址，避免同机 Sunshine 六通道监听冲突。
    let address = if cfg!(target_os = "windows") {
        std::net::Ipv4Addr::new(127, 0, 0, 2)
    } else {
        std::net::Ipv4Addr::LOCALHOST
    };
    LocalGameStreamEndpoint::from_base(address.into(), base_port)
}

async fn stop(run: &Arc<Running>, reason: StopReason) -> MediaResult<()> {
    let (stopped, route, route_closed) = {
        let s = run.state.lock().unwrap();
        (s.backend_stopped, s.route.clone(), s.route_closed)
    };
    if !stopped {
        match run.role {
            MediaRole::Client => {
                // io_gate只等待同步入队结束，不跨异步stop持锁；后端stop仍负责释放追踪的按键。
                {
                    let _gate = run.io_gate.lock().unwrap();
                    let _ = run.adapters.client.as_ref().ok_or_else(missing)?.input(
                        &InputBatchRequest {
                            schema_version: SchemaVersion,
                            media_id: run.context.media_id,
                            generation: run.context.generation,
                            events: vec![InputEvent::ReleaseAll {}],
                        },
                    );
                }
                run.adapters
                    .client
                    .as_ref()
                    .ok_or_else(missing)?
                    .stop(run.context.clone(), reason)
                    .await?;
            }
            MediaRole::Host => {
                if !route_closed {
                    if let Some(route) = route.clone() {
                        run.adapters
                            .route
                            .as_ref()
                            .ok_or_else(missing)?
                            .close(route)
                            .await?;
                    }
                    run.state.lock().unwrap().route_closed = true;
                }
                run.adapters
                    .host
                    .as_ref()
                    .ok_or_else(missing)?
                    .stop(run.context.clone(), reason)
                    .await?;
            }
        }
        run.state.lock().unwrap().backend_stopped = true;
    }
    if run.role == MediaRole::Client {
        super::stream_client::retire_ticket(run).await?;
    }
    if run.role == MediaRole::Client && !route_closed {
        if let Some(route) = route {
            run.adapters
                .route
                .as_ref()
                .ok_or_else(missing)?
                .close(route)
                .await?;
        }
        run.state.lock().unwrap().route_closed = true;
    }
    if let Some(close) = &run.adapters.close_transport {
        close().await?;
    }
    let hold = {
        let mut s = run.state.lock().unwrap();
        s.route.take();
        s.attempt.take();
        s.hold.take()
    };
    drop(hold);
    let auth = run.auth.clone();
    tokio::task::spawn_blocking(move || auth.close())
        .await
        .map_err(|_| {
            failure(
                MediaErrorCode::Internal,
                MediaStage::Stop,
                "媒体传输回收任务异常",
            )
        })?
}
fn resolve_start_result(
    result: MediaResult<()>,
    cancelled: bool,
    existing_error: Option<&MediaError>,
) -> (MediaResult<()>, bool) {
    if !cancelled {
        let emit = result.is_err();
        return (result, emit);
    }
    if let Some(existing) = existing_error {
        if !matches!(
            existing.code,
            MediaErrorCode::Cancelled | MediaErrorCode::PairingCancelled
        ) {
            return (Err(existing.clone()), false);
        }
    }
    (
        Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Request,
            "媒体启动已取消",
        )),
        true,
    )
}

fn missing() -> MediaError {
    failure(
        MediaErrorCode::Unsupported,
        MediaStage::Request,
        "所需媒体适配器未装配",
    )
}

#[cfg(test)]
#[path = "worker_tests.rs"]
mod tests;
