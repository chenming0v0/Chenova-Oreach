// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    cancellation::{Signal, StreamSignal},
    state::StartSpec,
    stream_wire::Envelope,
};
use oreach_media_api::*;
use std::{
    collections::VecDeque,
    sync::Arc,
    time::{Duration, Instant},
};

pub(crate) struct Record {
    pub request: StreamChangeRequestV2,
    pub display_id: Option<String>,
    pub changed_display: Option<DisplayInfo>,
    pub status: StreamStatusV2,
    pub key: StreamKey,
    pub epoch: u64,
    pub operation_id: OperationId,
    pub deadline: Instant,
    pub phase_deadline: Instant,
    pub signal: Arc<StreamSignal>,
    pub permit: Option<StreamPermit>,
    pub permit_deadline: Option<Instant>,
    pub drained: bool,
    pub old_client_joined: bool,
    pub old_host_joined: bool,
    pub started: bool,
    pub acknowledged: bool,
    pub inbox: VecDeque<Envelope>,
    pub replies: Vec<Envelope>,
}
pub(crate) struct StreamState {
    pub key: StreamKey,
    pub next_revision: u64,
    pub operation_id: OperationId,
    pub options: Option<StreamOptions>,
    pub client: Option<ClientStartRequest>,
    pub signal: Arc<StreamSignal>,
    pub ticket: Option<ObservationTicket>,
    pub records: Vec<Record>,
    pub active: Option<usize>,
    pub bitrate: Option<super::bitrate::LiveBitrate>,
    pub replay: VecDeque<Envelope>,
    pub input_paused: bool,
    pub retiring: bool,
    pub ever_presented: bool,
    pub offset: MediaStatistics,
    pub fps_origin: Option<(u64, u64)>,
    pub last_host: Option<HostStreamReceiptV2>,
    pub last_sink: Option<StreamRevision>,
}
impl StreamState {
    pub fn new(
        context: MediaContext,
        spec: &StartSpec,
        session: Arc<Signal>,
        operation_id: OperationId,
    ) -> Self {
        let client = match spec {
            StartSpec::Client(r) => Some((**r).clone()),
            _ => None,
        };
        Self {
            key: StreamKey {
                context,
                request_id: None,
                revision: StreamRevision::new(1).unwrap(),
            },
            next_revision: 2,
            operation_id,
            options: client.as_ref().map(|r| r.options.clone()),
            client,
            signal: Arc::new(StreamSignal::new(session)),
            ticket: None,
            records: vec![],
            active: None,
            bitrate: None,
            replay: VecDeque::new(),
            input_paused: false,
            retiring: false,
            ever_presented: false,
            offset: super::events::empty_statistics(),
            fps_origin: None,
            last_host: None,
            last_sink: None,
        }
    }
    pub fn stage(&mut self, index: usize, phase: StreamPhaseV2, seconds: u64) {
        let record = &mut self.records[index];
        record.status.phase = phase;
        record.phase_deadline =
            (Instant::now() + Duration::from_secs(seconds)).min(record.deadline);
        if matches!(phase, StreamPhaseV2::PeerPrepared | StreamPhaseV2::Draining) {
            if let Some(permit) = record.permit_deadline {
                record.phase_deadline = record.phase_deadline.min(permit);
            }
        }
    }
    pub fn stop(&mut self) {
        self.signal.cancel();
        self.input_paused = true;
        if let Some(index) = self.active {
            let record = &mut self.records[index];
            record.signal.cancel();
            if record.status.outcome == StreamOutcomeV2::Pending {
                record.status.outcome = StreamOutcomeV2::Stopped;
                record.status.error = Some(StreamErrorV2 {
                    code: StreamErrorCodeV2::Cancelled,
                    stage: StreamErrorStageV2::Stop,
                    detail: "会话已请求停止".into(),
                    retryable: false,
                });
            }
            record.status.phase = StreamPhaseV2::Stopping;
            record.status.current_stream_usable = false;
            record.status.cleanup_pending = true;
            record.status.remaining_ms = None;
        }
    }
    pub fn closed(&mut self) {
        for record in &mut self.records {
            if record.status.cleanup_pending {
                record.status.cleanup_pending = false;
                record.status.phase = StreamPhaseV2::Closed;
            }
        }
    }
}
pub(crate) fn stage_error(phase: StreamPhaseV2) -> StreamErrorStageV2 {
    match phase {
        StreamPhaseV2::Preparing | StreamPhaseV2::PeerPrepared => StreamErrorStageV2::Prepare,
        StreamPhaseV2::Draining => StreamErrorStageV2::Drain,
        StreamPhaseV2::Committing => StreamErrorStageV2::Commit,
        StreamPhaseV2::Starting => StreamErrorStageV2::Start,
        StreamPhaseV2::AwaitingReceipts => StreamErrorStageV2::AwaitingReceipts,
        StreamPhaseV2::Finalizing => StreamErrorStageV2::Finalize,
        _ => StreamErrorStageV2::Validate,
    }
}
