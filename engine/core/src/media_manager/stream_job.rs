// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::Running,
    stream_state::stage_error,
    stream_wire::{Body, Envelope},
};
use oreach_media_api::*;
use std::{
    future::Future,
    sync::{atomic::Ordering, Arc},
    time::{Duration, Instant},
};

pub(crate) fn check(run: &Running, index: usize) -> MediaResult<()> {
    run.auth.lease.validate()?;
    let state = run.state.lock().unwrap();
    let r = &state.stream.records[index];
    if state.stop.is_some()
        || r.epoch != run.stop_epoch.load(Ordering::Acquire)
        || r.signal.is_cancelled()
    {
        return Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Request,
            "流交易已取消",
        ));
    }
    if Instant::now() >= r.phase_deadline.min(r.deadline) {
        return Err(failure(
            MediaErrorCode::Timeout,
            MediaStage::Request,
            "流交易截止已到达",
        ));
    }
    if state.stream.active != Some(index) {
        return Err(failure(
            MediaErrorCode::StaleGeneration,
            MediaStage::Request,
            "流交易已失效",
        ));
    }
    state.route.as_ref().ok_or_else(missing)?.validate()?;
    if let Some(hold) = &state.hold {
        hold.validate()?;
    }
    Ok(())
}
pub(crate) fn missing() -> MediaError {
    failure(
        MediaErrorCode::Unsupported,
        MediaStage::Request,
        "流适配器未装配",
    )
}
pub(crate) fn phase(
    run: &Running,
    index: usize,
    phase: StreamPhaseV2,
    seconds: u64,
) -> MediaResult<()> {
    check(run, index)?;
    let mut state = run.state.lock().unwrap();
    if state.stop.is_some() {
        return Err(failure(
            MediaErrorCode::Cancelled,
            MediaStage::Request,
            "会话已停止",
        ));
    }
    state.stream.stage(index, phase, seconds);
    Ok(())
}
pub(crate) fn operation(run: &Arc<Running>, index: usize) -> OperationContext {
    let state = run.state.lock().unwrap();
    OperationContext {
        operation_id: state.stream.records[index].operation_id,
        cancellation: state.stream.records[index].signal.clone(),
        events: run.clone(),
    }
}
pub(crate) fn envelope(run: &Running, index: usize, body: Body) -> Envelope {
    let state = run.state.lock().unwrap();
    let r = &state.stream.records[index];
    Envelope::new(&run.context, &r.request, r.key.revision, body)
}
pub(crate) async fn send(run: &Arc<Running>, message: Envelope) -> MediaResult<()> {
    let wire = run.auth.wire.clone();
    tokio::task::spawn_blocking(move || wire.send_json(&message))
        .await
        .map_err(|_| {
            failure(
                MediaErrorCode::Internal,
                MediaStage::Request,
                "流控制发送任务异常",
            )
        })?
}
pub(crate) async fn reply(run: &Arc<Running>, index: usize, body: Body) -> MediaResult<()> {
    let message = envelope(run, index, body);
    {
        let mut state = run.state.lock().unwrap();
        let replies = &mut state.stream.records[index].replies;
        // 同类回执只保存最新观察，重复请求不延长截止或无界累积。
        if let Some(old) = replies
            .iter_mut()
            .find(|old| std::mem::discriminant(&old.body) == std::mem::discriminant(&message.body))
        {
            *old = message.clone();
        } else {
            replies.push(message.clone());
        }
    }
    send(run, message).await
}
pub(crate) async fn next(run: &Arc<Running>, index: usize) -> MediaResult<Envelope> {
    loop {
        check(run, index)?;
        let message = run.state.lock().unwrap().stream.records[index]
            .inbox
            .pop_front();
        if let Some(message) = message {
            return Ok(message);
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}
/// 取消或截止不会丢弃底层 future；后台 owner 必须真实返回后才能执行完整清理。
pub(crate) async fn owned<T>(
    run: &Arc<Running>,
    index: usize,
    future: impl Future<Output = MediaResult<T>>,
) -> MediaResult<T> {
    tokio::pin!(future);
    loop {
        tokio::select! {
            result = &mut future => return result,
            _ = tokio::time::sleep(Duration::from_millis(10)) => {
                let cancelled = run.state.lock().unwrap().stream.records[index].signal.is_cancelled();
                if cancelled { return future.await; }
            }
        }
    }
}
pub(crate) fn watchdog(run: &Running) {
    let stop = {
        let mut state = run.state.lock().unwrap();
        let Some(index) = state.stream.active else {
            return;
        };
        let r = &mut state.stream.records[index];
        if state_stopping(r) || Instant::now() < r.phase_deadline.min(r.deadline) {
            return;
        }
        r.signal.cancel();
        r.status.error = Some(StreamErrorV2 {
            code: if r.status.phase == StreamPhaseV2::AwaitingReceipts {
                StreamErrorCodeV2::ReceiptTimeout
            } else {
                StreamErrorCodeV2::Timeout
            },
            stage: stage_error(r.status.phase),
            detail: "流交易阶段超过截止".into(),
            retryable: false,
        });
        r.status.outcome = StreamOutcomeV2::Failed;
        r.status.remaining_ms = None;
        r.drained
    };
    if stop {
        let _ = run.request_stop(StopReason::Failed);
    }
}
fn state_stopping(r: &super::stream_state::Record) -> bool {
    r.status.outcome != StreamOutcomeV2::Pending || r.signal.is_cancelled()
}
pub(crate) fn finish(run: &Running, index: usize, result: MediaResult<()>) {
    let capability = run.stream_capability();
    let terminal_pending =
        run.terminal.lock().unwrap().is_some() || run.stream_terminal.lock().unwrap().is_some();
    let mut stop = false;
    {
        let mut state = run.state.lock().unwrap();
        let live = run.auth.lease.validate().is_ok()
            && !terminal_pending
            && state.stop.is_none()
            && state.route.as_ref().is_some_and(|r| r.validate().is_ok())
            && state.hold.as_ref().is_none_or(|h| h.validate().is_ok());
        let r = &mut state.stream.records[index];
        let success = result.is_ok()
            && live
            && r.epoch == run.stop_epoch.load(Ordering::Acquire)
            && Instant::now() < r.phase_deadline.min(r.deadline)
            && !r.signal.is_cancelled()
            && r.acknowledged
            && r.old_client_joined
            && r.old_host_joined
            && (run.role == MediaRole::Host
                || (r.started && r.status.observed.missing_for(&r.request.options).is_empty()));
        if success {
            r.status.outcome = if run.role == MediaRole::Client {
                StreamOutcomeV2::Applied
            } else {
                StreamOutcomeV2::Idle
            };
            // host 不对本地查询伪造 decoder 回执；其 ledger 仅保存 wire 终态。
            if run.role == MediaRole::Client {
                r.status.applied_revision = Some(r.key.revision);
            }
            r.status.phase = StreamPhaseV2::Stable;
            r.status.stream_revision = r.key.revision;
            r.status.current_stream_usable = true;
            r.status.cleanup_pending = false;
            r.status.remaining_ms = None;
            r.status.error = None;
            r.status.capability = capability;
            if run.role == MediaRole::Host {
                r.status.request_id = None;
                r.status.requested = None;
                r.status.from_stream_revision = None;
                r.status.to_stream_revision = None;
                r.status.missing_evidence.clear();
            }
            let key = r.key.clone();
            let options = r.request.options.clone();
            let host = r.status.observed.host.clone();
            let sink = r.status.observed.decoder.as_ref().map(|d| d.sink_instance);
            state.stream.key = key;
            state.stream.options = Some(options);
            state.stream.last_host = host;
            state.stream.last_sink = sink;
            state.stream.input_paused = false;
        } else if let Err(error) = result {
            if r.status.outcome == StreamOutcomeV2::Pending {
                r.status.outcome = StreamOutcomeV2::Failed;
                if r.status.error.is_none() {
                    r.status.error = Some(StreamErrorV2 {
                        code: if error.code == MediaErrorCode::InvalidInput
                            && matches!(
                                r.status.phase,
                                StreamPhaseV2::AwaitingReceipts | StreamPhaseV2::Finalizing
                            ) {
                            StreamErrorCodeV2::ObservedMismatch
                        } else {
                            map_error(error.code)
                        },
                        stage: stage_error(r.status.phase),
                        detail: error.detail,
                        retryable: false,
                    });
                }
            }
            r.status.remaining_ms = None;
            if r.drained
                || !live
                || matches!(
                    error.code,
                    MediaErrorCode::TransportClosed
                        | MediaErrorCode::Io
                        | MediaErrorCode::Unauthorized
                )
            {
                stop = true;
                r.status.current_stream_usable = false;
                r.status.cleanup_pending = true;
                r.status.phase = StreamPhaseV2::Stopping;
            } else {
                r.status.current_stream_usable = true;
                r.status.phase = StreamPhaseV2::Stable;
                state.stream.input_paused = false;
            }
        } else if !success && r.status.outcome == StreamOutcomeV2::Pending {
            stop = r.drained;
            r.status.outcome = StreamOutcomeV2::Failed;
            r.status.error = Some(StreamErrorV2 {
                code: StreamErrorCodeV2::Timeout,
                stage: stage_error(r.status.phase),
                detail: "最终发布前交易已失效".into(),
                retryable: false,
            });
            r.status.current_stream_usable = !r.drained && live;
            r.status.cleanup_pending = r.drained;
            r.status.phase = if r.drained {
                StreamPhaseV2::Stopping
            } else {
                StreamPhaseV2::Stable
            };
            r.status.remaining_ms = None;
        }
        state.stream.active = None;
    }
    if stop {
        let _ = run.request_stop(StopReason::Failed);
    }
}
pub(crate) fn map_error(code: MediaErrorCode) -> StreamErrorCodeV2 {
    match code {
        MediaErrorCode::Timeout => StreamErrorCodeV2::Timeout,
        MediaErrorCode::Cancelled => StreamErrorCodeV2::Cancelled,
        MediaErrorCode::Unauthorized => StreamErrorCodeV2::Unauthorized,
        MediaErrorCode::MtuUnsupported | MediaErrorCode::Unsupported => {
            StreamErrorCodeV2::ModeNotSupported
        }
        MediaErrorCode::PairingFailed => StreamErrorCodeV2::PairingFailed,
        MediaErrorCode::CertificateChanged => StreamErrorCodeV2::CertificateChanged,
        MediaErrorCode::TransportClosed => StreamErrorCodeV2::TransportClosed,
        _ => StreamErrorCodeV2::NativeFailure,
    }
}

pub(crate) async fn validate_route(run: &Arc<Running>, index: usize) -> MediaResult<()> {
    check(run, index)?;
    let route = run
        .state
        .lock()
        .unwrap()
        .route
        .clone()
        .ok_or_else(missing)?;
    let validation = run.stream_route_validation.clone().ok_or_else(missing)?;
    tokio::task::spawn_blocking(move || validation(&route))
        .await
        .map_err(|_| missing())??;
    check(run, index)
}
