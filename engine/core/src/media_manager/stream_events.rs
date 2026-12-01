// SPDX-License-Identifier: AGPL-3.0-only
use super::{cancellation::StreamSignal, state::Running};
use oreach_media_api::*;
use std::sync::{atomic::Ordering, Arc, Weak};

pub(crate) enum CallbackEnvelope {
    Session(BackendEvent),
    Stream { key: StreamKey, event: BackendEvent },
}
pub(crate) struct RevisionEvents {
    run: Weak<Running>,
    key: StreamKey,
    signal: Arc<StreamSignal>,
}
impl RevisionEvents {
    pub fn new(run: &Arc<Running>, key: StreamKey, signal: Arc<StreamSignal>) -> Arc<Self> {
        Arc::new(Self { run: Arc::downgrade(run), key, signal })
    }
}
impl BackendEvents for RevisionEvents {
    fn emit(&self, context: &MediaContext, event: BackendEvent) {
        let Some(run) = self.run.upgrade() else { return; };
        if context != &self.key.context || run.signal.is_cancelled() { return; }
        if matches!(&event, BackendEvent::StopRequested(StopReason::SurfaceLost | StopReason::CaptureRevoked | StopReason::TransportLost)) {
            run.enqueue(CallbackEnvelope::Session(event));
        } else if !self.signal.is_cancelled() {
            run.enqueue(CallbackEnvelope::Stream { key: self.key.clone(), event });
        }
    }
}
impl Running {
    pub fn enqueue(&self, envelope: CallbackEnvelope) {
        let (event, stream) = match &envelope {
            CallbackEnvelope::Session(event) => (event, false),
            CallbackEnvelope::Stream { key, event } => {
                let state = self.state.lock().unwrap();
                if state.stop.is_some() || state.stream.retiring || state.stream.key != *key { return; }
                (event, true)
            }
        };
        if matches!(event, BackendEvent::Error(_) | BackendEvent::StopRequested(_)) {
            // 会话终结独立保留，旧流终结不能占据它的槽位。
            let mut slot = if stream { self.stream_terminal.lock().unwrap() } else { self.terminal.lock().unwrap() };
            if slot.is_none() { *slot = Some(envelope); }
        } else if self.callback_tx.try_send(envelope).is_err() {
            self.overflow.store(true, Ordering::Release);
        }
    }
    pub fn callback(&self, envelope: CallbackEnvelope) {
        match envelope {
            CallbackEnvelope::Session(event) => self.backend_event(event),
            CallbackEnvelope::Stream { key, event } => {
                {
                    let state = self.state.lock().unwrap();
                    if state.stop.is_some() || state.stream.retiring || state.stream.key != key { return; }
                }
                self.backend_event(event);
            }
        }
    }
    pub fn stream_operation(self: &Arc<Self>) -> OperationContext {
        let state = self.state.lock().unwrap();
        OperationContext { operation_id: state.snapshot.operation.operation_id,
            cancellation: state.stream.signal.clone(),
            events: RevisionEvents::new(self, state.stream.key.clone(), state.stream.signal.clone()) }
    }
}
pub(crate) fn project(statistics: &mut MediaStatistics, offset: &MediaStatistics) {
    statistics.frames_received = statistics.frames_received.saturating_add(offset.frames_received);
    statistics.frames_decoded = statistics.frames_decoded.saturating_add(offset.frames_decoded);
    statistics.audio_packets_received = statistics.audio_packets_received.saturating_add(offset.audio_packets_received);
    statistics.audio_frames_decoded = statistics.audio_frames_decoded.saturating_add(offset.audio_frames_decoded);
    statistics.audio_frames_played = statistics.audio_frames_played.saturating_add(offset.audio_frames_played);
    statistics.audio_frames_captured = statistics.audio_frames_captured.saturating_add(offset.audio_frames_captured);
    statistics.video_packets_dropped = statistics.video_packets_dropped.saturating_add(offset.video_packets_dropped);
    statistics.oversize_datagrams = statistics.oversize_datagrams.saturating_add(offset.oversize_datagrams);
}
