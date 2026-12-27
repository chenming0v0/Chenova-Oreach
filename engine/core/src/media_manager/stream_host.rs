// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::Running,
    stream_change::{record, rejection},
    stream_job::*,
    stream_wire::{Body, Envelope, ResultStatus},
};
use oreach_media_api::*;
use std::{
    sync::Arc,
    time::{Duration, Instant},
};

pub(crate) fn incoming(run: &Running, message: Envelope) {
    if run.signal.is_cancelled() || !message.matches(&run.context) || !message.for_role(run.role) {
        return;
    }
    let capability = run.stream_capability();
    let mut state = run.state.lock().unwrap();
    if let Body::Prepare {
        options,
        display_id,
    } = &message.body
    {
        if run.role != MediaRole::Host {
            return;
        }
        if let Some(index) = state
            .stream
            .records
            .iter()
            .position(|r| r.request.request_id == message.request_id)
        {
            let r = &mut state.stream.records[index];
            let original = Envelope::new(
                &run.context,
                &r.request,
                r.key.revision,
                message.body.clone(),
            );
            if !message.same_transaction(&original)
                || r.request.options != *options
                || r.display_id != *display_id
            {
                let mut response = message;
                response.body = Body::Rejected {
                    code: StreamErrorCodeV2::RequestConflict,
                    detail: "同请求标识的内容冲突".into(),
                };
                if state.stream.replay.len() < 16 {
                    state.stream.replay.push_back(response);
                }
            } else if let Some(ready) = r.replies.first().cloned() {
                if state.stream.replay.len() < 16 {
                    state.stream.replay.push_back(ready);
                }
            }
            return;
        }
        let reason = if state.stream.active.is_some() {
            Some(StreamErrorCodeV2::Busy)
        } else if state.stream.records.len() >= STREAM_CHANGE_MAX_REQUESTS {
            Some(StreamErrorCodeV2::AttemptLimit)
        } else if message.from_stream_revision != state.stream.key.revision
            || message.to_stream_revision.get() < state.stream.next_revision
        {
            Some(StreamErrorCodeV2::StaleRevision)
        } else if !capability.can_change_current {
            capability.reason
        } else if display_id.is_some() && !run.peer_supports_display_switch() {
            Some(StreamErrorCodeV2::UnsupportedOptionChange)
        } else if state.stop.is_some() || state.route.as_ref().is_none_or(|r| r.validate().is_err())
        {
            Some(StreamErrorCodeV2::SessionStopping)
        } else {
            None
        };
        if let Some(code) = reason {
            let request = StreamChangeRequestV2 {
                schema_version: StreamSchemaVersion,
                session_id: run.context.session_id.clone(),
                target: MediaTarget {
                    schema_version: SchemaVersion,
                    media_id: run.context.media_id,
                    generation: run.context.generation,
                },
                request_id: message.request_id.clone(),
                expected_stream_revision: message.from_stream_revision,
                options: options.clone(),
            };
            let key = StreamKey {
                context: run.context.clone(),
                request_id: Some(request.request_id.clone()),
                revision: message.to_stream_revision,
            };
            let status = rejection(run, &state, &request, capability, code);
            let display_id = display_id.clone();
            let mut response = message;
            response.body = Body::Rejected {
                code,
                detail: "host当前不能准备流切换".into(),
            };
            if state.stream.records.len() < STREAM_CHANGE_MAX_REQUESTS {
                let mut saved = record(run, request, status, key, display_id);
                saved.replies.push(response.clone());
                state.stream.records.push(saved);
            }
            if state.stream.replay.len() < 16 {
                state.stream.replay.push_back(response);
            }
            return;
        }
        let request = StreamChangeRequestV2 {
            schema_version: StreamSchemaVersion,
            session_id: run.context.session_id.clone(),
            target: MediaTarget {
                schema_version: SchemaVersion,
                media_id: run.context.media_id,
                generation: run.context.generation,
            },
            request_id: message.request_id.clone(),
            expected_stream_revision: message.from_stream_revision,
            options: options.clone(),
        };
        let mut status = rejection(
            run,
            &state,
            &request,
            capability,
            StreamErrorCodeV2::ChangeInProgress,
        );
        status.outcome = StreamOutcomeV2::Pending;
        status.phase = StreamPhaseV2::Preparing;
        status.to_stream_revision = Some(message.to_stream_revision);
        status.error = None;
        status.current_stream_usable = true;
        let key = StreamKey {
            context: run.context.clone(),
            request_id: Some(request.request_id.clone()),
            revision: message.to_stream_revision,
        };
        let index = state.stream.records.len();
        state
            .stream
            .records
            .push(record(run, request, status, key, display_id.clone()));
        state.stream.active = Some(index);
        state.stream.next_revision = message.to_stream_revision.get().saturating_add(1);
        return;
    }
    let Some(index) = state
        .stream
        .records
        .iter()
        .position(|r| r.request.request_id == message.request_id)
    else {
        return;
    };
    let active = state.stream.active == Some(index);
    let r = &mut state.stream.records[index];
    if !message.same_transaction(&Envelope::new(
        &run.context,
        &r.request,
        r.key.revision,
        message.body.clone(),
    )) {
        return;
    }
    let cached = r
        .replies
        .iter()
        .find(|reply| {
            matches!(
                (&message.body, &reply.body),
                (Body::Commit { .. }, Body::Committed { .. })
                    | (Body::Result { .. }, Body::ResultAck { .. })
                    | (Body::Abort { .. }, Body::Aborted { .. })
            )
        })
        .cloned();
    if let Some(reply) = cached {
        let same_result = match (&message.body, &reply.body) {
            (Body::Result { status, .. }, Body::ResultAck { status: old, .. }) => status == old,
            (
                Body::Commit {
                    old_client_joined, ..
                },
                _,
            ) => *old_client_joined,
            _ => true,
        };
        if same_result
            && valid_permit(&message.body, r.permit.as_ref())
            && state.stream.replay.len() < 16
        {
            state.stream.replay.push_back(reply);
        }
        return;
    }
    if !active || !valid_permit(&message.body, r.permit.as_ref()) {
        return;
    }
    if !phase_allows(&message.body, r.status.phase, r.drained) {
        return;
    }
    if matches!(message.body, Body::Abort { .. }) && !r.drained {
        r.signal.cancel();
    }
    if r.inbox.len() < 16 && !r.inbox.contains(&message) {
        r.inbox.push_back(message);
    }
}
fn valid_permit(body: &Body, permit: Option<&StreamPermit>) -> bool {
    match body {
        Body::Commit { permit_id, .. }
        | Body::Committed { permit_id, .. }
        | Body::Receipt { permit_id, .. }
        | Body::Result { permit_id, .. }
        | Body::ResultAck { permit_id, .. } => permit.is_some_and(|p| p.permit_id == *permit_id),
        Body::Abort { permit_id, .. } => permit_id
            .as_ref()
            .is_none_or(|id| permit.is_some_and(|p| &p.permit_id == id)),
        Body::Aborted { permit_id, .. } => {
            permit.is_none()
                || permit_id
                    .as_ref()
                    .is_none_or(|id| permit.is_some_and(|p| &p.permit_id == id))
        }
        _ => true,
    }
}
fn phase_allows(body: &Body, phase: StreamPhaseV2, drained: bool) -> bool {
    use StreamPhaseV2::*;
    match body {
        Body::Ready { .. } | Body::Rejected { .. } => phase == Preparing,
        Body::Commit {
            old_client_joined: true,
            ..
        } => phase == PeerPrepared,
        Body::Committed {
            old_host_joined: true,
            ..
        } => phase == Committing,
        Body::Receipt { .. } => {
            matches!(phase, Committing | Starting | AwaitingReceipts | Finalizing)
        }
        Body::Result { .. } => phase == AwaitingReceipts,
        Body::ResultAck { .. } => phase == Finalizing,
        Body::Abort { .. } | Body::Aborted { .. } => {
            !drained && matches!(phase, Preparing | PeerPrepared)
        }
        _ => false,
    }
}
pub(crate) async fn run(run: Arc<Running>, index: usize) -> MediaResult<()> {
    let host = run.stream_adapters.host.clone().ok_or_else(missing)?;
    let prepare = {
        let state = run.state.lock().unwrap();
        let r = &state.stream.records[index];
        StreamPrepare {
            key: r.key.clone(),
            from_revision: r.request.expected_stream_revision,
            options: r.request.options.clone(),
            display_id: r.display_id.clone(),
        }
    };
    if !super::stream_change::supported_host_options(&prepare.options)
        || run.state.lock().unwrap().route.as_ref().is_none_or(|r| {
            r.descriptor().max_datagram_size.is_none_or(|n| {
                n < prepare.options.packet_size + STREAM_DATAGRAM_HEADER_BYTES as u32
            })
        })
    {
        reply(
            &run,
            index,
            Body::Rejected {
                code: StreamErrorCodeV2::ModeNotSupported,
                detail: "流模式或路径数据报容量不支持请求".into(),
            },
        )
        .await?;
        return Err(missing());
    }
    if let Err(error) = validate_route(&run, index).await {
        reply(
            &run,
            index,
            Body::Rejected {
                code: map_error(error.code),
                detail: error.detail.clone(),
            },
        )
        .await?;
        return Err(error);
    }
    let permit = match owned(
        &run,
        index,
        host.prepare(
            run.auth.lease.clone(),
            prepare.clone(),
            operation(&run, index),
        ),
    )
    .await
    {
        Ok(permit) => permit,
        Err(error) => {
            reply(
                &run,
                index,
                Body::Rejected {
                    code: map_error(error.code),
                    detail: error.detail.clone(),
                },
            )
            .await?;
            return Err(error);
        }
    };
    if permit.key != prepare.key {
        return Err(failure(
            MediaErrorCode::StaleGeneration,
            MediaStage::Negotiation,
            "host许可不属于当前交易",
        ));
    }
    run.state.lock().unwrap().stream.records[index].permit = Some(permit.clone());
    if check(&run, index).is_err() {
        let usable = abort_host(&run, index, &host, permit.clone()).await?;
        if !run.signal.is_cancelled() {
            reply(
                &run,
                index,
                Body::Aborted {
                    permit_id: Some(permit.permit_id),
                    old_stream_usable: usable,
                },
            )
            .await?;
        }
        if !usable {
            run.state.lock().unwrap().stream.records[index].drained = true;
        }
        return Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Negotiation,
            "准备已撤销",
        ));
    }
    phase(&run, index, StreamPhaseV2::PeerPrepared, 20)?;
    reply(
        &run,
        index,
        Body::Ready {
            permit_id: permit.permit_id.clone(),
            old_session_serial: permit.old_session_serial,
            prepare_ttl_ms: STREAM_PREPARE_PERMIT_MS,
        },
    )
    .await?;
    let committed = loop {
        match next(&run, index).await {
            Ok(message) => match message.body {
                Body::Commit {
                    permit_id,
                    old_client_joined: true,
                } if permit_id == permit.permit_id => break true,
                Body::Abort { .. } => break false,
                _ => {}
            },
            Err(_) => break false,
        }
    };
    if !committed {
        let usable = abort_host(&run, index, &host, permit.clone()).await?;
        if !run.signal.is_cancelled() {
            reply(
                &run,
                index,
                Body::Aborted {
                    permit_id: Some(permit.permit_id),
                    old_stream_usable: usable,
                },
            )
            .await?;
        }
        if !usable {
            run.state.lock().unwrap().stream.records[index].drained = true;
        }
        return Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Negotiation,
            "准备窗口已撤销或超时",
        ));
    }
    phase(
        &run,
        index,
        StreamPhaseV2::Committing,
        if prepare.display_id.is_some() { 35 } else { 10 },
    )?;
    {
        let mut state = run.state.lock().unwrap();
        if state.stop.is_some() {
            return Err(failure(
                MediaErrorCode::Cancelled,
                MediaStage::Stop,
                "会话已停止",
            ));
        }
        let r = &mut state.stream.records[index];
        r.drained = true;
        r.old_client_joined = true;
        r.status.current_stream_usable = false;
    }
    let joined = owned(
        &run,
        index,
        host.drain_and_arm(permit.clone(), operation(&run, index)),
    )
    .await?;
    if joined.permit() != &permit {
        return Err(failure(
            MediaErrorCode::StaleGeneration,
            MediaStage::Negotiation,
            "host回收证明不属于当前许可",
        ));
    }
    check(&run, index)?;
    let route = run
        .state
        .lock()
        .unwrap()
        .route
        .clone()
        .ok_or_else(missing)?;
    let routes = run.stream_adapters.route.as_ref().ok_or_else(missing)?;
    let proof = owned(
        &run,
        index,
        routes.quiesce(route.clone(), prepare.from_revision),
    )
    .await?;
    check(&run, index)?;
    owned(
        &run,
        index,
        routes.activate(route, proof, permit.key.clone()),
    )
    .await?;
    check(&run, index)?;
    {
        let mut state = run.state.lock().unwrap();
        state.stream.key = permit.key.clone();
        state.stream.records[index].old_host_joined = true;
    }
    reply(
        &run,
        index,
        Body::Committed {
            permit_id: permit.permit_id.clone(),
            old_host_joined: true,
            route_revision: permit.key.revision,
            display: joined.display().cloned(),
        },
    )
    .await?;
    // client restart(15s)、回执(10s)、结果确认(5s)共用剩余硬截止。
    phase(&run, index, StreamPhaseV2::AwaitingReceipts, 30)?;
    let mut last = None;
    let mut next_observe = Instant::now();
    loop {
        check(&run, index)?;
        if Instant::now() >= next_observe {
            let source = host.clone();
            let observing = permit.clone();
            let value = tokio::task::spawn_blocking(move || source.observe(&observing))
                .await
                .map_err(|_| missing())??;
            if let Some(value) = value {
                if value.permit != permit || value.host.session_serial <= permit.old_session_serial
                {
                    return Err(failure(
                        MediaErrorCode::StaleGeneration,
                        MediaStage::Negotiation,
                        "host观察属于旧流",
                    ));
                }
                if last.as_ref() != Some(&value.host) {
                    super::stream_receipts::host_receipt(
                        &run,
                        index,
                        Body::Receipt {
                            permit_id: permit.permit_id.clone(),
                            host: value.host.clone(),
                        },
                    )?;
                    reply(
                        &run,
                        index,
                        Body::Receipt {
                            permit_id: permit.permit_id.clone(),
                            host: value.host.clone(),
                        },
                    )
                    .await?;
                    last = Some(value.host);
                }
            }
            next_observe = Instant::now() + Duration::from_millis(25);
        }
        let message = run.state.lock().unwrap().stream.records[index]
            .inbox
            .pop_front();
        if let Some(message) = message {
            if let Body::Result {
                permit_id,
                status,
                missing_evidence,
                error,
            } = message.body
            {
                if permit_id != permit.permit_id {
                    continue;
                }
                if status != ResultStatus::Applied
                    || !missing_evidence.is_empty()
                    || error.is_some()
                    || !last
                        .as_ref()
                        .is_some_and(|h| h.matches_requested(&prepare.options))
                {
                    return Err(failure(
                        MediaErrorCode::InvalidState,
                        MediaStage::Negotiation,
                        "客户端未完成严格参数确认",
                    ));
                }
                phase(&run, index, StreamPhaseV2::Finalizing, 5)?;
                owned(&run, index, host.finish(permit.clone())).await?;
                check(&run, index)?;
                reply(
                    &run,
                    index,
                    Body::ResultAck {
                        permit_id: permit.permit_id,
                        status,
                    },
                )
                .await?;
                run.state.lock().unwrap().stream.records[index].acknowledged = true;
                return Ok(());
            }
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}

async fn abort_host(
    run: &Arc<Running>,
    index: usize,
    host: &Arc<dyn HostStreamControl>,
    permit: StreamPermit,
) -> MediaResult<bool> {
    let result = owned(run, index, host.abort_prepare(permit)).await;
    if !matches!(result, Ok(true)) {
        // 无法确认旧流仍可用时必须走完整停止，不能清除准备窗口后继续展示可用。
        run.state.lock().unwrap().stream.records[index].drained = true;
    }
    result
}
