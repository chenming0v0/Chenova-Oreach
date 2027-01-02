// SPDX-License-Identifier: AGPL-3.0-only
use super::{failure, state::Running};
use oreach_media_api::*;
use std::collections::VecDeque;
#[derive(Default)]
pub(crate) struct Journal {
    seq: u64,
    queue: VecDeque<MediaEvent>,
}
impl Journal {
    pub fn read(&self, request: EventsRequest) -> MediaResult<EventsResponse> {
        request.validate()?;
        if request.after_seq > self.seq {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "事件游标超过已发布序号",
            ));
        }
        let oldest = self.queue.front().map_or(0, |e| e.seq);
        let events: Vec<_> = self
            .queue
            .iter()
            .filter(|e| e.seq > request.after_seq)
            .take(request.max as usize)
            .cloned()
            .collect();
        Ok(EventsResponse {
            schema_version: SchemaVersion,
            next_after_seq: events.last().map_or(request.after_seq, |e| e.seq),
            events,
            oldest_seq: oldest,
            latest_seq: self.seq,
            gap: oldest > request.after_seq.saturating_add(1),
        })
    }
}
impl Running {
    pub fn publish(&self, event: MediaEventKind) {
        let Some(owner) = self.owner.upgrade() else {
            return;
        };
        let mut journal = owner.events.lock().unwrap();
        let mut state = self.state.lock().unwrap();
        if matches!(
            state.snapshot.phase,
            MediaPhase::Stopping | MediaPhase::Closed
        ) && !matches!(
            &event,
            MediaEventKind::OperationCompleted { .. }
                | MediaEventKind::Error { .. }
                | MediaEventKind::Closed { .. }
                | MediaEventKind::PhaseChanged {
                    phase: MediaPhase::Stopping | MediaPhase::Closed
                }
        ) {
            return;
        }
        journal.seq += 1;
        state.snapshot.last_seq = journal.seq;
        let item = MediaEvent {
            schema_version: SchemaVersion,
            seq: journal.seq,
            context: self.context.clone(),
            operation_id: Some(match &event {
                MediaEventKind::OperationCompleted { operation } => operation.operation_id,
                _ => state.snapshot.operation.operation_id,
            }),
            event,
        };
        if journal.queue.len() == 512 {
            journal.queue.pop_front();
        }
        journal.queue.push_back(item);
    }
    pub fn phase(&self, phase: MediaPhase) {
        session_log::record(
            "engine",
            "media.phase",
            &format!(
                "media_id={} generation={} role={:?} phase={:?}",
                self.context.media_id.0, self.context.generation.0, self.role, phase
            ),
            phase == MediaPhase::Closed,
        );
        {
            let mut state = self.state.lock().unwrap();
            if matches!(
                state.snapshot.phase,
                MediaPhase::Closed | MediaPhase::Stopping
            ) && phase != MediaPhase::Closed
            {
                return;
            }
            state.snapshot.phase = phase;
        }
        self.publish(MediaEventKind::PhaseChanged { phase });
    }
    pub fn complete(&self, id: OperationId, outcome: MediaResult<()>) {
        let op = {
            let mut state = self.state.lock().unwrap();
            let Some(op) = state.operations.get_mut(&id) else {
                return;
            };
            if op.state != OperationState::Pending {
                return;
            }
            op.state = match &outcome {
                Ok(()) => OperationState::Succeeded,
                Err(e)
                    if matches!(
                        e.code,
                        MediaErrorCode::Cancelled | MediaErrorCode::PairingCancelled
                    ) =>
                {
                    OperationState::Cancelled
                }
                Err(_) => OperationState::Failed,
            };
            op.error = outcome.err();
            let op = op.clone();
            if state.snapshot.operation.operation_id == id {
                state.snapshot.operation = op.clone();
            }
            op
        };
        self.publish(MediaEventKind::OperationCompleted { operation: op });
    }
    pub fn error(&self, mut error: MediaError) {
        session_log::record("engine", "media.error", &format!(
            "media_id={} generation={} role={:?} code={:?} stage={:?} upstream_code={:?} retryable={}",
            self.context.media_id.0, self.context.generation.0, self.role,
            error.code, error.stage, error.upstream_code, error.retryable), true);
        error.detail = error.detail.chars().take(512).collect();
        let replace = {
            let mut state = self.state.lock().unwrap();
            let replace =
                should_replace_error(state.snapshot.error.as_ref(), state.snapshot.phase, &error);
            if replace {
                state.snapshot.error = Some(error.clone());
            }
            replace
        };
        if replace {
            self.publish(MediaEventKind::Error { error });
        }
    }
    pub fn backend_event(&self, event: BackendEvent) {
        if matches!(
            self.state.lock().unwrap().snapshot.phase,
            MediaPhase::Closed | MediaPhase::Stopping
        ) {
            return;
        }
        match event {
            BackendEvent::ConnectionStarted if self.role == MediaRole::Client => {
                if self.state.lock().unwrap().last_presented.is_none() {
                    self.phase(MediaPhase::WaitingForFrame);
                }
                self.publish(MediaEventKind::ConnectionStarted {});
            }
            BackendEvent::HostActive if self.role == MediaRole::Host => {
                self.phase(MediaPhase::HostActive);
                self.publish(MediaEventKind::HostActive {});
            }
            BackendEvent::FramePresented {
                frame_index,
                pts_us,
                monotonic_us,
            } if self.role == MediaRole::Client => {
                let (first, first_in_stream) = {
                    let mut s = self.state.lock().unwrap();
                    if matches!(s.snapshot.phase, MediaPhase::Stopping | MediaPhase::Closed) {
                        return;
                    }
                    if s.last_presented.is_some_and(|last| frame_index <= last) {
                        return;
                    }
                    let first_in_stream = s.last_presented.is_none();
                    let first = !s.stream.ever_presented;
                    s.stream.ever_presented = true;
                    s.last_presented = Some(frame_index);
                    s.snapshot.statistics.frames_presented += 1;
                    s.snapshot.statistics.last_presented_pts_us = Some(pts_us);
                    s.snapshot.statistics.last_presented_monotonic_us = Some(monotonic_us);
                    let frames = s.snapshot.statistics.frames_presented;
                    let (origin_frames, origin_us) =
                        *s.stream.fps_origin.get_or_insert((frames, monotonic_us));
                    if let Some(window_us) =
                        StreamRevision::new(monotonic_us.saturating_sub(origin_us))
                    {
                        let revision = s.stream.key.revision;
                        if let Some(index) = s.stream.active {
                            s.stream.records[index].status.observed.measured =
                                Some(MeasuredStreamV2 {
                                    stream_revision: revision,
                                    frames: frames - origin_frames,
                                    window_us,
                                    presented_fps: (frames - origin_frames) as f64 * 1_000_000.0
                                        / window_us.get() as f64,
                                });
                        }
                    }
                    (first, first_in_stream)
                };
                if first_in_stream {
                    self.phase(MediaPhase::Streaming);
                }
                if first {
                    self.publish(MediaEventKind::FirstFramePresented {
                        frame_index,
                        pts_us,
                        monotonic_us,
                    });
                }
            }
            BackendEvent::FrameDecoded { frame_index, .. } => {
                let mut s = self.state.lock().unwrap();
                if s.last_decoded.is_none_or(|last| frame_index > last) {
                    s.last_decoded = Some(frame_index);
                    s.snapshot.statistics.frames_decoded += 1;
                }
            }
            BackendEvent::AudioPlayed {
                cumulative_frames, ..
            } => {
                let mut s = self.state.lock().unwrap();
                s.snapshot.statistics.audio_frames_played =
                    s.snapshot.statistics.audio_frames_played.max(
                        s.stream
                            .offset
                            .audio_frames_played
                            .saturating_add(cumulative_frames),
                    );
            }
            BackendEvent::ApplicationSelected(app) => {
                self.state.lock().unwrap().snapshot.selected_app = Some(app.clone());
                self.publish(MediaEventKind::ApplicationSelected { app });
            }
            BackendEvent::Statistics(mut statistics) => {
                let mut s = self.state.lock().unwrap();
                super::stream_events::project(&mut statistics, &s.stream.offset);
                // 呈现统计只由真实FramePresented累计，普通统计不能制造首帧。
                statistics.frames_presented = s.snapshot.statistics.frames_presented;
                statistics.last_presented_pts_us = s.snapshot.statistics.last_presented_pts_us;
                statistics.last_presented_monotonic_us =
                    s.snapshot.statistics.last_presented_monotonic_us;
                statistics.frames_decoded = statistics
                    .frames_decoded
                    .max(s.snapshot.statistics.frames_decoded);
                statistics.audio_frames_played = statistics
                    .audio_frames_played
                    .max(s.snapshot.statistics.audio_frames_played);
                // 原生协议统计和平台解码统计各自上报，平台空值不能清掉接收采样。
                if statistics.reception.is_none() {
                    statistics.reception = s.snapshot.statistics.reception.clone();
                }
                statistics.decoder_name = statistics
                    .decoder_name
                    .or_else(|| s.snapshot.statistics.decoder_name.clone());
                s.snapshot.statistics = statistics.clone();
                drop(s);
                self.publish(MediaEventKind::Statistics { statistics });
            }
            BackendEvent::Error(error) => {
                self.error(error);
                let _ = self.request_stop(StopReason::Failed);
            }
            BackendEvent::StopRequested(reason) => {
                let _ = self.request_stop(reason);
            }
            BackendEvent::IdrRequested => {
                if let Some(request) = &self.adapters.request_idr {
                    if let Err(e) = request(&self.context) {
                        self.error(e);
                    }
                }
            }
            // 配对状态只由关联当前attempt的可信control通道推进。
            _ => {}
        }
    }
}
fn is_cancelled_error(code: MediaErrorCode) -> bool {
    matches!(
        code,
        MediaErrorCode::Cancelled | MediaErrorCode::PairingCancelled
    )
}

fn should_replace_error(
    existing: Option<&MediaError>,
    phase: MediaPhase,
    incoming: &MediaError,
) -> bool {
    let Some(existing) = existing else {
        return true;
    };
    let existing_cancelled = is_cancelled_error(existing.code);
    let incoming_cancelled = is_cancelled_error(incoming.code);
    if existing_cancelled && !incoming_cancelled {
        return true;
    }
    if incoming_cancelled {
        return false;
    }
    !matches!(phase, MediaPhase::Stopping | MediaPhase::Closed)
}

pub(crate) fn empty_statistics() -> MediaStatistics {
    MediaStatistics {
        frames_received: 0,
        frames_decoded: 0,
        frames_presented: 0,
        last_presented_pts_us: None,
        last_presented_monotonic_us: None,
        audio_packets_received: 0,
        audio_frames_decoded: 0,
        audio_frames_played: 0,
        audio_frames_captured: 0,
        reception: None,
        presentation_timing: None,
        video_packets_dropped: 0,
        oversize_datagrams: 0,
        video_queue_age_us: 0,
        decoder_name: None,
        encoder_name: None,
        audio_source: None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn err(code: MediaErrorCode, stage: MediaStage) -> MediaError {
        failure(code, stage, "test")
    }

    #[test]
    fn preserves_non_cancelled_error_against_cancelled_and_stopping_errors() {
        let root = err(MediaErrorCode::Unsupported, MediaStage::Pairing);
        let cancelled = err(MediaErrorCode::Cancelled, MediaStage::Request);
        let later_io = err(MediaErrorCode::Io, MediaStage::Stop);

        assert!(should_replace_error(
            None,
            MediaPhase::Negotiating,
            &cancelled
        ));
        assert!(!should_replace_error(
            Some(&root),
            MediaPhase::Negotiating,
            &cancelled
        ));
        assert!(!should_replace_error(
            Some(&root),
            MediaPhase::Stopping,
            &cancelled
        ));
        assert!(!should_replace_error(
            Some(&root),
            MediaPhase::Stopping,
            &later_io
        ));
        assert!(!should_replace_error(
            Some(&root),
            MediaPhase::Closed,
            &later_io
        ));
        assert!(should_replace_error(
            Some(&cancelled),
            MediaPhase::Stopping,
            &root
        ));
    }
}
