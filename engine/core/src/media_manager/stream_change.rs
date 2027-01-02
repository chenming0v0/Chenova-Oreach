// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    cancellation::StreamSignal,
    failure,
    state::{MediaManager, RunState, Running},
    stream_state::Record,
};
use oreach_media_api::*;
use std::{
    collections::VecDeque,
    sync::{atomic::Ordering, Arc},
    time::{Duration, Instant},
};

impl MediaManager {
    pub(super) fn stream_target(
        &self,
        session: &str,
        target: &MediaTarget,
    ) -> MediaResult<Arc<Running>> {
        let run = self.target(target.media_id, target.generation)?;
        if run.context.session_id != session {
            return Err(failure(
                MediaErrorCode::StaleGeneration,
                MediaStage::Request,
                "流请求不属于当前批准",
            ));
        }
        Ok(run)
    }
    pub(crate) fn stream_status(
        &self,
        request: StreamStatusRequestV2,
    ) -> MediaResult<StreamStatusV2> {
        let run = self.stream_target(&request.session_id, &request.target)?;
        let capability = run.stream_capability();
        let state = run.state.lock().unwrap();
        if run.role == MediaRole::Host && request.request_id.is_none() {
            return Ok(idle(&run, &state, capability));
        }
        let exact = request.request_id.is_some();
        let record = if let Some(id) = request.request_id {
            Some(
                state
                    .stream
                    .records
                    .iter()
                    .find(|r| r.request.request_id == id)
                    .ok_or_else(|| {
                        failure(
                            MediaErrorCode::StaleHandle,
                            MediaStage::Request,
                            "流请求标识不存在",
                        )
                    })?,
            )
        } else {
            state
                .stream
                .active
                .map(|i| &state.stream.records[i])
                .or_else(|| state.stream.records.last())
        };
        let mut status = match record {
            Some(record) => view(record, &state, capability),
            None => idle(&run, &state, capability),
        };
        if !exact && state.stop.is_some() && status.request_id.is_some() {
            if status.outcome != StreamOutcomeV2::Failed {
                status.outcome = StreamOutcomeV2::Stopped;
            }
            status.applied_revision = None;
            status.current_stream_usable = false;
            status.cleanup_pending = state.snapshot.phase != MediaPhase::Closed;
            status.phase = if status.cleanup_pending {
                StreamPhaseV2::Stopping
            } else {
                StreamPhaseV2::Closed
            };
            status.remaining_ms = None;
        }
        Ok(status)
    }
    pub(crate) fn request_stream_change(
        &self,
        request: StreamChangeRequestV2,
        display_id: Option<String>,
    ) -> MediaResult<StreamStatusV2> {
        let run = self.stream_target(&request.session_id, &request.target)?;
        let capability = run.stream_capability();
        let display_allowed = display_id.as_ref().is_none_or(|id| {
            run.peer_displays()
                .is_some_and(|catalog| catalog.allows(id))
        });
        let caps = run
            .adapters
            .client
            .as_ref()
            .map(|c| c.capabilities_for_size(request.options.width, request.options.height));
        let mut state = run.state.lock().unwrap();
        // 先确认目标，再幂等查找，最后才比较 revision。
        if let Some(old) = state
            .stream
            .records
            .iter()
            .find(|r| r.request.request_id == request.request_id)
        {
            return Ok(if old.request == request && old.display_id == display_id {
                view(old, &state, capability)
            } else {
                rejection(
                    &run,
                    &state,
                    &request,
                    capability,
                    StreamErrorCodeV2::RequestConflict,
                )
            });
        }
        let reason = if state.stop.is_some() || run.auth.lease.validate().is_err() {
            Some(StreamErrorCodeV2::SessionStopping)
        } else if state.stream.records.len() >= STREAM_CHANGE_MAX_REQUESTS {
            Some(StreamErrorCodeV2::AttemptLimit)
        } else if state.stream.active.is_some()
            || state.stream.bitrate.as_ref().is_some_and(|b| b.pending())
        {
            Some(StreamErrorCodeV2::Busy)
        } else if request.expected_stream_revision != state.stream.key.revision {
            Some(StreamErrorCodeV2::StaleRevision)
        } else if run.role != MediaRole::Client || state.snapshot.phase != MediaPhase::Streaming {
            Some(StreamErrorCodeV2::InvalidState)
        } else if !capability.can_change_current {
            capability.reason
        } else if !display_allowed
            || state
                .stream
                .options
                .as_ref()
                .is_none_or(|o| !request.supported_options(o))
        {
            Some(StreamErrorCodeV2::UnsupportedOptionChange)
        } else if !caps.as_ref().is_some_and(|c| {
            c.available
                && c.codecs
                    .iter()
                    .any(|c| c.supports_options(&request.options))
        }) || state.stream.client.as_ref().is_none_or(|initial| {
            let mut changed = initial.clone();
            changed.options = request.options.clone();
            changed.validate_for(&run.auth.lease).is_err()
        }) || state.route.as_ref().is_none_or(|r| {
            r.validate().is_err()
                || r.descriptor().max_datagram_size.is_none_or(|n| {
                    n < request.options.packet_size + STREAM_DATAGRAM_HEADER_BYTES as u32
                })
        }) {
            Some(StreamErrorCodeV2::ModeNotSupported)
        } else if state.hold.as_ref().is_none_or(|h| h.validate().is_err()) {
            Some(StreamErrorCodeV2::SurfaceLost)
        } else {
            None
        };
        if let Some(reason) = reason {
            let status = rejection(&run, &state, &request, capability, reason);
            if state.stream.records.len() < STREAM_CHANGE_MAX_REQUESTS {
                let key = state.stream.key.clone();
                state
                    .stream
                    .records
                    .push(record(&run, request, status.clone(), key, display_id));
            }
            return Ok(status);
        }
        let to = StreamRevision::new(state.stream.next_revision).ok_or_else(|| {
            failure(
                MediaErrorCode::InvalidState,
                MediaStage::Request,
                "流代次耗尽",
            )
        })?;
        state.stream.next_revision = to.get().checked_add(1).ok_or_else(|| {
            failure(
                MediaErrorCode::InvalidState,
                MediaStage::Request,
                "流代次耗尽",
            )
        })?;
        let mut status = rejection(
            &run,
            &state,
            &request,
            capability,
            StreamErrorCodeV2::ChangeInProgress,
        );
        status.outcome = StreamOutcomeV2::Pending;
        status.phase = StreamPhaseV2::Preparing;
        status.to_stream_revision = Some(to);
        status.error = None;
        status.remaining_ms = Some(5000);
        status.missing_evidence = StreamObservationsV2::empty().missing_for(&request.options);
        let key = StreamKey {
            context: run.context.clone(),
            request_id: Some(request.request_id.clone()),
            revision: to,
        };
        let index = state.stream.records.len();
        state
            .stream
            .records
            .push(record(&run, request, status.clone(), key, display_id));
        state.stream.active = Some(index);
        Ok(status)
    }
}
pub(crate) fn record(
    run: &Running,
    request: StreamChangeRequestV2,
    status: StreamStatusV2,
    key: StreamKey,
    display_id: Option<String>,
) -> Record {
    let now = Instant::now();
    Record {
        request,
        display_id,
        changed_display: None,
        status,
        key,
        operation_id: OperationId(super::next_id()),
        epoch: run.stop_epoch.load(Ordering::Acquire),
        deadline: now + Duration::from_millis(STREAM_CHANGE_TOTAL_TIMEOUT_MS),
        phase_deadline: now + Duration::from_secs(5),
        signal: Arc::new(StreamSignal::new(run.signal.clone())),
        permit: None,
        permit_deadline: None,
        drained: false,
        old_client_joined: false,
        old_host_joined: false,
        started: false,
        acknowledged: false,
        inbox: VecDeque::new(),
        replies: vec![],
    }
}
pub(crate) fn idle(
    run: &Running,
    state: &RunState,
    mut capability: StreamCapabilityV2,
) -> StreamStatusV2 {
    if state.stop.is_some() {
        capability.can_change_current = false;
        capability.reason = Some(StreamErrorCodeV2::SessionStopping);
    } else if state.stream.active.is_some() {
        capability.can_change_current = false;
        capability.reason = Some(StreamErrorCodeV2::ChangeInProgress);
    } else if !matches!(
        state.snapshot.phase,
        MediaPhase::Streaming | MediaPhase::HostActive
    ) {
        capability.can_change_current = false;
        capability.reason = Some(StreamErrorCodeV2::InvalidState);
    }
    StreamStatusV2 {
        schema_version: StreamSchemaVersion,
        session_id: run.context.session_id.clone(),
        target: MediaTarget {
            schema_version: SchemaVersion,
            media_id: run.context.media_id,
            generation: run.context.generation,
        },
        request_id: None,
        outcome: if state.stop.is_some() {
            StreamOutcomeV2::Stopped
        } else {
            StreamOutcomeV2::Idle
        },
        phase: if state.snapshot.phase == MediaPhase::Closed {
            StreamPhaseV2::Closed
        } else if state.stop.is_some() {
            StreamPhaseV2::Stopping
        } else {
            StreamPhaseV2::Stable
        },
        stream_revision: state.stream.key.revision,
        applied_revision: None,
        from_stream_revision: None,
        to_stream_revision: None,
        requested: None,
        capability,
        current_stream_usable: state.stop.is_none()
            && matches!(
                state.snapshot.phase,
                MediaPhase::Streaming | MediaPhase::HostActive
            ),
        cleanup_pending: state.stop.is_some() && state.snapshot.phase != MediaPhase::Closed,
        remaining_ms: None,
        observed: StreamObservationsV2::empty(),
        missing_evidence: vec![],
        error: None,
    }
}
pub(crate) fn rejection(
    run: &Running,
    state: &RunState,
    request: &StreamChangeRequestV2,
    mut capability: StreamCapabilityV2,
    code: StreamErrorCodeV2,
) -> StreamStatusV2 {
    capability.can_change_current = false;
    capability.reason = Some(code);
    let mut status = idle(run, state, capability);
    status.request_id = Some(request.request_id.clone());
    status.from_stream_revision = Some(request.expected_stream_revision);
    status.requested = Some(request.options.clone());
    status.outcome = if matches!(
        code,
        StreamErrorCodeV2::PeerStreamChangeUnsupported
            | StreamErrorCodeV2::AdapterUnsupported
            | StreamErrorCodeV2::UnsupportedOptionChange
    ) {
        StreamOutcomeV2::Unsupported
    } else {
        StreamOutcomeV2::Rejected
    };
    status.error = Some(StreamErrorV2 {
        code,
        stage: StreamErrorStageV2::Validate,
        detail: format!("当前流切换被拒绝：{code:?}"),
        retryable: false,
    });
    status
}
fn view(record: &Record, state: &RunState, mut capability: StreamCapabilityV2) -> StreamStatusV2 {
    let mut status = record.status.clone();
    if status.outcome == StreamOutcomeV2::Pending {
        status.remaining_ms = Some(
            record
                .phase_deadline
                .min(record.deadline)
                .saturating_duration_since(Instant::now())
                .as_millis() as u64,
        );
    }
    if state.stop.is_some() {
        capability.can_change_current = false;
        capability.reason = Some(StreamErrorCodeV2::SessionStopping);
    } else if state.stream.active.is_some() {
        capability.can_change_current = false;
        capability.reason = Some(StreamErrorCodeV2::ChangeInProgress);
    }
    if state.stop.is_some() && status.outcome != StreamOutcomeV2::Applied {
        status.current_stream_usable = false;
    }
    status.capability = capability;
    status
}

pub(crate) fn supported_host_options(options: &StreamOptions) -> bool {
    (1..=8192).contains(&options.width)
        && (1..=8192).contains(&options.height)
        && [30, 60, 90, 120, 144].contains(&options.fps)
        && (2000..=500000).contains(&options.bitrate_kbps)
        && matches!(
            options.codec,
            VideoCodec::H264 | VideoCodec::Hevc | VideoCodec::Av1
        )
        && options.bit_depth == 8
        && !options.hdr
}

#[cfg(test)]
mod codec_option_tests {
    use super::supported_host_options;
    use oreach_media_api::{StreamOptions, VideoCodec};

    fn options(codec: VideoCodec) -> StreamOptions {
        StreamOptions {
            width: 1920,
            height: 1080,
            fps: 60,
            bitrate_kbps: 12000,
            codec,
            bit_depth: 8,
            hdr: false,
            audio: oreach_media_api::AudioMode::Stereo,
            packet_size: 1200,
        }
    }

    #[test]
    fn accepts_all_supported_sdr8_wire_codecs() {
        for codec in [VideoCodec::H264, VideoCodec::Hevc, VideoCodec::Av1] {
            assert!(supported_host_options(&options(codec)));
        }
    }

    #[test]
    fn advanced_codecs_still_reject_non_sdr8_requests() {
        for codec in [VideoCodec::Hevc, VideoCodec::Av1] {
            let mut request = options(codec);
            request.bit_depth = 10;
            assert!(!supported_host_options(&request));
            request.bit_depth = 8;
            request.hdr = true;
            assert!(!supported_host_options(&request));
        }
    }
}
