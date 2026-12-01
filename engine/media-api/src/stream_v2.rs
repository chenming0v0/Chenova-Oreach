// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_stream_models.py 生成；v1 字段表保持独立。
use crate::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StreamOutcomeV2 {
    Idle,
    Pending,
    Applied,
    Unsupported,
    Rejected,
    Failed,
    Stopped,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StreamPhaseV2 {
    Stable,
    Validating,
    Preparing,
    PeerPrepared,
    Draining,
    Committing,
    Starting,
    AwaitingReceipts,
    Finalizing,
    Stopping,
    Closed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StreamErrorStageV2 {
    Validate,
    Prepare,
    Drain,
    Commit,
    Start,
    Observe,
    AwaitingReceipts,
    Finalize,
    Stop,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StreamErrorCodeV2 {
    PeerStreamChangeUnsupported,
    AdapterUnsupported,
    UnsupportedOptionChange,
    StaleRevision,
    Busy,
    RequestConflict,
    ModeNotSupported,
    AttemptLimit,
    ChangeInProgress,
    SessionStopping,
    ReceiptTimeout,
    Timeout,
    Cancelled,
    Unauthorized,
    PairingFailed,
    CertificateChanged,
    ObservedMismatch,
    NativeFailure,
    TransportClosed,
    SurfaceLost,
    CaptureRevoked,
    MissingEvidence,
    InvalidState,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MissingStreamEvidence {
    HostSessionParameters,
    DecoderOutputDimensions,
    FirstNewFrame,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HostStreamSourceV2 {
    SunshineEncoderSession,
    MediacodecOutputFormat,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DecoderOutputSourceV2 {
    AvcodecReceiveFrame,
    MediacodecOutputFormat,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamChangeRequestV2 {
    pub schema_version: StreamSchemaVersion,
    pub session_id: String,
    pub target: MediaTarget,
    pub request_id: StreamRequestId,
    pub expected_stream_revision: StreamRevision,
    pub options: StreamOptions,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamStatusRequestV2 {
    pub schema_version: StreamSchemaVersion,
    pub session_id: String,
    pub target: MediaTarget,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub request_id: Option<StreamRequestId>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamErrorV2 {
    pub code: StreamErrorCodeV2,
    pub stage: StreamErrorStageV2,
    pub detail: String,
    pub retryable: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamCapabilityV2 {
    pub control_version: u32,
    pub route_epoch_version: u32,
    pub can_change_current: bool,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub reason: Option<StreamErrorCodeV2>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct EncoderAcceptedV2 {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub encoder_bitrate_bps: u64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct EncoderActualV2 {
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub width: Option<u32>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub height: Option<u32>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub fps_num: Option<u32>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub fps_den: Option<u32>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub encoder_bitrate_bps: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HostStreamReceiptV2 {
    pub source: HostStreamSourceV2,
    pub process_instance: StreamRequestId,
    pub session_serial: StreamRevision,
    pub config_revision: StreamRevision,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub probe_round: Option<u64>,
    pub encoder: String,
    pub backend: String,
    pub rtsp_budget_kbps: u32,
    pub rtsp_encoder_bitrate_kbps: u32,
    pub accepted: EncoderAcceptedV2,
    pub actual: EncoderActualV2,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub first_idr_pts_us: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DecoderOutputV2 {
    pub source: DecoderOutputSourceV2,
    pub sink_instance: StreamRevision,
    pub decoder_serial: StreamRevision,
    pub frame_index: u64,
    pub pts_us: u64,
    pub coded_width: u32,
    pub coded_height: u32,
    pub visible_width: u32,
    pub visible_height: u32,
    pub implementation: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct FirstPresentedV2 {
    pub sink_instance: StreamRevision,
    pub decoder_serial: StreamRevision,
    pub frame_index: u64,
    pub pts_us: u64,
    pub monotonic_us: u64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MeasuredStreamV2 {
    pub stream_revision: StreamRevision,
    pub frames: u64,
    pub window_us: StreamRevision,
    pub presented_fps: f64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamObservationsV2 {
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub host: Option<HostStreamReceiptV2>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub decoder: Option<DecoderOutputV2>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub first_presented: Option<FirstPresentedV2>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub measured: Option<MeasuredStreamV2>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamStatusV2 {
    pub schema_version: StreamSchemaVersion,
    pub session_id: String,
    pub target: MediaTarget,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub request_id: Option<StreamRequestId>,
    pub outcome: StreamOutcomeV2,
    pub phase: StreamPhaseV2,
    pub stream_revision: StreamRevision,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub applied_revision: Option<StreamRevision>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub from_stream_revision: Option<StreamRevision>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub to_stream_revision: Option<StreamRevision>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub requested: Option<StreamOptions>,
    pub capability: StreamCapabilityV2,
    pub current_stream_usable: bool,
    pub cleanup_pending: bool,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub remaining_ms: Option<u64>,
    pub observed: StreamObservationsV2,
    pub missing_evidence: Vec<MissingStreamEvidence>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub error: Option<StreamErrorV2>,
}
