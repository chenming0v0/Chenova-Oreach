// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::Running,
    stream_job::{check, missing},
    stream_wire::Body,
};
use oreach_media_api::*;
use std::{sync::Arc, time::Duration};
fn mismatch() -> MediaError {
    failure(
        MediaErrorCode::InvalidInput,
        MediaStage::Negotiation,
        "实际流观察与当前交易不匹配",
    )
}
pub(crate) fn host_receipt(run: &Running, index: usize, body: Body) -> MediaResult<()> {
    let Body::Receipt { permit_id, host } = body else {
        return Ok(());
    };
    let mut state = run.state.lock().unwrap();
    let previous = state.stream.last_host.clone();
    let r = &mut state.stream.records[index];
    let Some(permit) = &r.permit else {
        return Ok(());
    };
    if permit.permit_id != permit_id || host.session_serial <= permit.old_session_serial {
        return Ok(());
    }
    if previous.as_ref().is_some_and(|p| {
        p.process_instance != host.process_instance
            || p.session_serial >= host.session_serial
            || p.config_revision >= host.config_revision
    }) {
        return Err(mismatch());
    }
    if let Some(old) = &r.status.observed.host {
        if host.process_instance != old.process_instance
            || host.session_serial != old.session_serial
            || host.config_revision != old.config_revision
            || host.probe_round != old.probe_round
        {
            return Err(mismatch());
        }
        // 允许同一实际 session 的缺项补齐，不允许倒退或变更已观察参数。
        if old.actual.width.is_some() && old.actual.width != host.actual.width
            || old.actual.height.is_some() && old.actual.height != host.actual.height
            || old.actual.fps_num.is_some() && old.actual.fps_num != host.actual.fps_num
            || old.actual.fps_den.is_some() && old.actual.fps_den != host.actual.fps_den
            || old.actual.encoder_bitrate_bps.is_some()
                && old.actual.encoder_bitrate_bps != host.actual.encoder_bitrate_bps
        {
            return Err(mismatch());
        }
    }
    let o = &r.request.options;
    if host.accepted.width != o.width
        || host.accepted.height != o.height
        || host.accepted.fps != o.fps
        || host.rtsp_budget_kbps != o.bitrate_kbps
        || host.rtsp_encoder_bitrate_kbps == 0
        || host.accepted.encoder_bitrate_bps != u64::from(host.rtsp_encoder_bitrate_kbps) * 1000
        || host.actual.width.is_some_and(|v| v != o.width)
        || host.actual.height.is_some_and(|v| v != o.height)
        || host
            .actual
            .encoder_bitrate_bps
            .is_some_and(|v| v != host.accepted.encoder_bitrate_bps)
        || matches!((host.actual.fps_num, host.actual.fps_den), (Some(n), Some(d)) if d == 0 || u64::from(n) != u64::from(o.fps) * u64::from(d))
    {
        r.status.error = Some(StreamErrorV2 {
            code: StreamErrorCodeV2::ObservedMismatch,
            stage: StreamErrorStageV2::Observe,
            detail: "host实际编码参数与本次请求或RTSP归一目标不一致".into(),
            retryable: false,
        });
        return Err(mismatch());
    }
    r.status.observed.host = Some(host);
    r.status.missing_evidence = r.status.observed.missing_for(&r.request.options);
    Ok(())
}
pub(crate) async fn collect(run: &Arc<Running>, index: usize) -> MediaResult<()> {
    let observer = run
        .stream_adapters
        .observation
        .clone()
        .ok_or_else(missing)?;
    let ticket = run
        .state
        .lock()
        .unwrap()
        .stream
        .ticket
        .clone()
        .ok_or_else(missing)?;
    loop {
        check(run, index)?;
        loop {
            let message = run.state.lock().unwrap().stream.records[index]
                .inbox
                .pop_front();
            let Some(message) = message else {
                break;
            };
            host_receipt(run, index, message.body)?;
        }
        let source = observer.clone();
        let reading = ticket.clone();
        let observation = tokio::task::spawn_blocking(move || source.read(&reading))
            .await
            .map_err(|_| missing())??;
        check(run, index)?;
        {
            let mut state = run.state.lock().unwrap();
            let old_sink = state.stream.last_sink;
            let r = &mut state.stream.records[index];
            if let Some(value) = observation {
                if value.ticket != ticket || ticket.key() != &r.key {
                    return Err(mismatch());
                }
                if old_sink == Some(value.decoder.sink_instance) {
                    return Err(mismatch());
                }
                if !value.decoder.matches_requested(&r.request.options) {
                    return Err(mismatch());
                }
                if let Some(old) = &r.status.observed.decoder {
                    if old.sink_instance != value.decoder.sink_instance
                        || old.decoder_serial > value.decoder.decoder_serial
                    {
                        return Err(mismatch());
                    }
                    if old.decoder_serial == value.decoder.decoder_serial
                        && old.frame_index > value.decoder.frame_index
                    {
                        continue;
                    }
                }
                // 每次采用同一 getter 快照，decoder 恢复后旧首帧不能组合成功。
                r.status.observed.decoder = Some(value.decoder);
                r.status.observed.first_presented = value.first_presented;
            }
            r.status.missing_evidence = r.status.observed.missing_for(&r.request.options);
            if r.status.missing_evidence.is_empty() {
                return Ok(());
            }
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}

/// ACK 后重新读取同一预约，decoder 恢复或实际观察丢失必须阻止最终发布。
pub(crate) async fn final_check(run: &Arc<Running>, index: usize) -> MediaResult<()> {
    let source = run
        .stream_adapters
        .observation
        .clone()
        .ok_or_else(missing)?;
    let ticket = run
        .state
        .lock()
        .unwrap()
        .stream
        .ticket
        .clone()
        .ok_or_else(missing)?;
    let reading = ticket.clone();
    let value = tokio::task::spawn_blocking(move || source.read(&reading))
        .await
        .map_err(|_| missing())??;
    check(run, index)?;
    let value = value.ok_or_else(mismatch)?;
    let mut state = run.state.lock().unwrap();
    let r = &mut state.stream.records[index];
    if value.ticket != ticket
        || ticket.key() != &r.key
        || r.status.observed.decoder.as_ref().is_none_or(|old| {
            old.sink_instance != value.decoder.sink_instance
                || old.decoder_serial != value.decoder.decoder_serial
        })
    {
        return Err(mismatch());
    }
    r.status.observed.decoder = Some(value.decoder);
    r.status.observed.first_presented = value.first_presented;
    r.status.missing_evidence = r.status.observed.missing_for(&r.request.options);
    if !r.status.missing_evidence.is_empty() {
        return Err(mismatch());
    }
    Ok(())
}
