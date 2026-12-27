// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    cancellation::StreamSignal,
    failure,
    state::Running,
    stream_job::*,
    stream_wire::{Body, ResultStatus},
};
use oreach_media_api::*;
use std::{
    sync::Arc,
    time::{Duration, Instant},
};

pub(crate) async fn run(run: Arc<Running>, index: usize) -> MediaResult<()> {
    let result = change(&run, index).await;
    if result.is_err() {
        let (drained, rejected, permit) = {
            let state = run.state.lock().unwrap();
            let r = &state.stream.records[index];
            (
                r.drained,
                r.status.outcome == StreamOutcomeV2::Rejected,
                r.permit.clone(),
            )
        };
        if !drained && !rejected && !run.signal.is_cancelled() {
            abort(&run, index, permit.map(|p| p.permit_id)).await?;
        }
    }
    result
}
async fn change(run: &Arc<Running>, index: usize) -> MediaResult<()> {
    check(run, index)?;
    if let Err(error) = validate_route(run, index).await {
        let mut state = run.state.lock().unwrap();
        let record = &mut state.stream.records[index];
        record.status.outcome = StreamOutcomeV2::Rejected;
        record.status.error = Some(StreamErrorV2 {
            code: map_error(error.code),
            stage: StreamErrorStageV2::Validate,
            detail: error.detail.clone(),
            retryable: false,
        });
        return Err(error);
    }
    let (options, display_id) = {
        let state = run.state.lock().unwrap();
        let record = &state.stream.records[index];
        (record.request.options.clone(), record.display_id.clone())
    };
    send(
        run,
        envelope(
            run,
            index,
            Body::Prepare {
                options,
                display_id: display_id.clone(),
            },
        ),
    )
    .await?;
    let permit = loop {
        match next(run, index).await?.body {
            Body::Ready {
                permit_id,
                old_session_serial,
                prepare_ttl_ms,
            } if prepare_ttl_ms > 0 && prepare_ttl_ms <= STREAM_PREPARE_PERMIT_MS => {
                let key = {
                    let mut state = run.state.lock().unwrap();
                    state.stream.records[index].permit_deadline =
                        Some(Instant::now() + Duration::from_millis(prepare_ttl_ms));
                    state.stream.records[index].key.clone()
                };
                break StreamPermit {
                    key,
                    permit_id,
                    old_session_serial,
                };
            }
            Body::Rejected { code, detail } => {
                let mut state = run.state.lock().unwrap();
                let r = &mut state.stream.records[index];
                r.status.outcome = StreamOutcomeV2::Rejected;
                r.status.error = Some(StreamErrorV2 {
                    code,
                    stage: StreamErrorStageV2::Prepare,
                    detail,
                    retryable: false,
                });
                return Err(failure(
                    MediaErrorCode::Unsupported,
                    MediaStage::Negotiation,
                    "host拒绝准备流切换",
                ));
            }
            _ => {}
        }
    };
    run.state.lock().unwrap().stream.records[index].permit = Some(permit.clone());
    phase(run, index, StreamPhaseV2::PeerPrepared, 10)?;
    let old_ticket = run.state.lock().unwrap().stream.ticket.clone();
    if let Some(ticket) = old_ticket {
        let source = run
            .stream_adapters
            .observation
            .clone()
            .ok_or_else(missing)?;
        let value = tokio::task::spawn_blocking(move || source.read(&ticket))
            .await
            .map_err(|_| missing())??;
        if let Some(value) = value {
            run.state.lock().unwrap().stream.last_sink = Some(value.decoder.sink_instance);
        }
    }
    {
        let _gate = run.io_gate.lock().unwrap();
        check(run, index)?;
        {
            let mut state = run.state.lock().unwrap();
            if state.stop.is_some() {
                return Err(failure(
                    MediaErrorCode::Cancelled,
                    MediaStage::Stop,
                    "会话已停止",
                ));
            }
            state.stream.input_paused = true;
            state.stream.retiring = true;
            state.stream.records[index].drained = true;
            state.stream.records[index].status.current_stream_usable = false;
        }
        run.adapters
            .client
            .as_ref()
            .ok_or_else(missing)?
            .input(&InputBatchRequest {
                schema_version: SchemaVersion,
                media_id: run.context.media_id,
                generation: run.context.generation,
                events: vec![InputEvent::ReleaseAll {}],
            })?;
    }
    phase(run, index, StreamPhaseV2::Draining, 10)?;
    run.state.lock().unwrap().stream.signal.cancel();
    let client = run.adapters.client.as_ref().ok_or_else(missing)?;
    client.interrupt(&run.context);
    owned(
        run,
        index,
        client.stop(run.context.clone(), StopReason::User),
    )
    .await?;
    {
        let mut state = run.state.lock().unwrap();
        state.backend_stopped = true;
        state.stream.records[index].old_client_joined = true;
    }
    check(run, index)?;
    retire_ticket(run).await?;
    let route = run
        .state
        .lock()
        .unwrap()
        .route
        .clone()
        .ok_or_else(missing)?;
    let route_control = run.stream_adapters.route.as_ref().ok_or_else(missing)?;
    let from = run.state.lock().unwrap().stream.records[index]
        .request
        .expected_stream_revision;
    let proof = owned(run, index, route_control.quiesce(route.clone(), from)).await?;
    check(run, index)?;
    phase(
        run,
        index,
        StreamPhaseV2::Committing,
        if display_id.is_some() { 35 } else { 10 },
    )?;
    send(
        run,
        envelope(
            run,
            index,
            Body::Commit {
                permit_id: permit.permit_id.clone(),
                old_client_joined: true,
            },
        ),
    )
    .await?;
    let changed_display = loop {
        match next(run, index).await?.body {
            Body::Committed {
                permit_id,
                old_host_joined: true,
                route_revision,
                display,
            } if permit_id == permit.permit_id && route_revision == permit.key.revision => {
                let matches = match (display_id.as_deref(), display.as_ref()) {
                    (None, None) => true,
                    (Some(SUPER_SCREEN_ID), Some(actual)) => actual.virtual_display,
                    (Some(selected), Some(actual)) => selected == actual.display_id,
                    _ => false,
                };
                if !matches {
                    return Err(failure(
                        MediaErrorCode::InvalidState,
                        MediaStage::Negotiation,
                        "被控端显示器回执与请求不匹配",
                    ));
                }
                break display;
            }
            Body::Rejected { .. } | Body::Aborted { .. } => {
                return Err(failure(
                    MediaErrorCode::InvalidState,
                    MediaStage::Negotiation,
                    "host提交失败",
                ))
            }
            message @ Body::Receipt { .. } => {
                super::stream_receipts::host_receipt(run, index, message)?;
            }
            _ => {}
        }
    };
    {
        let mut state = run.state.lock().unwrap();
        let record = &mut state.stream.records[index];
        record.old_host_joined = true;
        record.changed_display = changed_display;
    }
    owned(
        run,
        index,
        route_control.activate(route.clone(), proof, permit.key.clone()),
    )
    .await?;
    check(run, index)?;
    phase(run, index, StreamPhaseV2::Starting, 15)?;
    let request = {
        let mut state = run.state.lock().unwrap();
        if state.stop.is_some() {
            return Err(failure(
                MediaErrorCode::Cancelled,
                MediaStage::Stop,
                "会话已停止",
            ));
        }
        let mut initial = state.stream.client.clone().ok_or_else(missing)?;
        if let Some(display) = state.stream.records[..=index]
            .iter()
            .rev()
            .find_map(|record| {
                (record.status.outcome == StreamOutcomeV2::Applied || record.key == permit.key)
                    .then_some(record.changed_display.as_ref())
                    .flatten()
            })
        {
            initial.offer.display = display.clone();
        }
        let options = state.stream.records[index].request.options.clone();
        state.stream.offset = state.snapshot.statistics.clone();
        state.snapshot.statistics.reception = None;
        state.last_decoded = None;
        state.last_presented = None;
        state.stream.fps_origin = None;
        state.stream.key = permit.key.clone();
        state.stream.records[index].status.stream_revision = permit.key.revision;
        state.stream.operation_id = state.stream.records[index].operation_id;
        state.stream.signal = Arc::new(StreamSignal::new(run.signal.clone()));
        state.stream.retiring = false;
        state.backend_stopped = false;
        ClientStart {
            context: run.context.clone(),
            lease: run.auth.lease.clone(),
            route,
            offer: initial.offer,
            options,
            surface_id: initial.surface_id,
        }
    };
    arm_ticket(run).await?;
    check(run, index)?;
    let op = run.stream_operation();
    let id = owned(
        run,
        index,
        run.stream_adapters
            .client
            .as_ref()
            .ok_or_else(missing)?
            .restart(request, permit.key.clone(), op),
    )
    .await?;
    if id != run.context.media_id {
        return Err(failure(
            MediaErrorCode::StaleHandle,
            MediaStage::Negotiation,
            "新客户端返回错误媒体标识",
        ));
    }
    check(run, index)?;
    run.state.lock().unwrap().stream.records[index].started = true;
    phase(run, index, StreamPhaseV2::AwaitingReceipts, 10)?;
    super::stream_receipts::collect(run, index).await?;
    phase(run, index, StreamPhaseV2::Finalizing, 5)?;
    send(
        run,
        envelope(
            run,
            index,
            Body::Result {
                permit_id: permit.permit_id.clone(),
                status: ResultStatus::Applied,
                missing_evidence: vec![],
                error: None,
            },
        ),
    )
    .await?;
    loop {
        match next(run, index).await?.body {
            Body::ResultAck {
                permit_id,
                status: ResultStatus::Applied,
            } if permit_id == permit.permit_id => break,
            message @ Body::Receipt { .. } => {
                super::stream_receipts::host_receipt(run, index, message)?;
            }
            _ => {}
        }
    }
    check(run, index)?;
    super::stream_receipts::final_check(run, index).await?;
    // Applied 只由唯一 worker 消费任务完成并在停止锁存检查后发布。
    run.state.lock().unwrap().stream.records[index].acknowledged = true;
    Ok(())
}
async fn abort(
    run: &Arc<Running>,
    index: usize,
    permit: Option<StreamRequestId>,
) -> MediaResult<()> {
    send(
        run,
        envelope(
            run,
            index,
            Body::Abort {
                permit_id: permit.clone(),
                reason: StreamErrorCodeV2::Cancelled,
            },
        ),
    )
    .await?;
    let deadline = Instant::now() + Duration::from_millis(STREAM_PREPARE_PERMIT_MS);
    loop {
        run.auth.lease.validate()?;
        if run.signal.is_cancelled() {
            return Err(failure(
                MediaErrorCode::Cancelled,
                MediaStage::Stop,
                "会话已停止",
            ));
        }
        let message = run.state.lock().unwrap().stream.records[index]
            .inbox
            .pop_front();
        match message.map(|m| m.body) {
            Some(Body::Aborted {
                permit_id,
                old_stream_usable,
            }) if permit.is_none() || permit_id == permit => {
                if !old_stream_usable {
                    run.state.lock().unwrap().stream.records[index].drained = true;
                    return Err(failure(
                        MediaErrorCode::TransportClosed,
                        MediaStage::Negotiation,
                        "旧host流已结束",
                    ));
                }
                return Ok(());
            }
            Some(Body::Rejected { .. }) => return Ok(()),
            _ => {}
        }
        if Instant::now() >= deadline {
            // 未取得旧流可用确认时，交完整停止链等待真实回收。
            run.state.lock().unwrap().stream.records[index].drained = true;
            return Err(failure(
                MediaErrorCode::Timeout,
                MediaStage::Negotiation,
                "准备撤销未确认旧流仍可用",
            ));
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}
pub(crate) async fn arm_ticket(run: &Arc<Running>) -> MediaResult<()> {
    let Some(observer) = run
        .stream_adapters
        .observation
        .clone()
        .filter(|o| o.supported())
    else {
        return Ok(());
    };
    let key = run.state.lock().unwrap().stream.key.clone();
    let ticket = tokio::task::spawn_blocking(move || observer.arm(key))
        .await
        .map_err(|_| missing())??;
    run.state.lock().unwrap().stream.ticket = Some(ticket);
    Ok(())
}
pub(crate) async fn retire_ticket(run: &Arc<Running>) -> MediaResult<()> {
    let ticket = run.state.lock().unwrap().stream.ticket.clone();
    if let Some(ticket) = ticket {
        let observer = run
            .stream_adapters
            .observation
            .clone()
            .ok_or_else(missing)?;
        tokio::task::spawn_blocking(move || observer.retire(ticket))
            .await
            .map_err(|_| missing())??;
        run.state.lock().unwrap().stream.ticket = None;
    }
    Ok(())
}
