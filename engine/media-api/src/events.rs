// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_models.py 生成；修改字段表后重新生成。
use crate::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaPhase {
    Idle,
    AwaitingPermission,
    PreparingHost,
    Pairing,
    Negotiating,
    WaitingForFrame,
    Streaming,
    HostActive,
    Stopping,
    Closed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OperationKind {
    HostPrepare,
    ClientStart,
    Pair,
    Stop,
    Cancel,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OperationState {
    Pending,
    Succeeded,
    Failed,
    Cancelled,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct OperationSnapshot {
    pub operation_id: OperationId,
    pub media_id: MediaSessionId,
    pub generation: Generation,
    pub kind: OperationKind,
    pub state: OperationState,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub error: Option<MediaError>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ClientReceptionStatistics {
    pub stream_instance: u64,
    pub width: u32,
    pub height: u32,
    pub video_bytes: u64,
    pub sample_monotonic_us: u64,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub round_trip_ms: Option<u32>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub packet_loss_percent: Option<f32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub local_cursor: Option<bool>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaStatistics {
    pub frames_received: u64,
    pub frames_decoded: u64,
    pub frames_presented: u64,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub last_presented_pts_us: Option<u64>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub last_presented_monotonic_us: Option<u64>,
    pub audio_packets_received: u64,
    pub audio_frames_decoded: u64,
    pub audio_frames_played: u64,
    pub audio_frames_captured: u64,
    pub video_packets_dropped: u64,
    pub oversize_datagrams: u64,
    pub video_queue_age_us: u64,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub decoder_name: Option<String>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub encoder_name: Option<String>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub audio_source: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reception: Option<ClientReceptionStatistics>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaSnapshot {
    pub schema_version: SchemaVersion,
    pub context: MediaContext,
    pub role: MediaRole,
    pub phase: MediaPhase,
    pub last_seq: u64,
    pub operation: OperationSnapshot,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub route: Option<RouteDescriptor>,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub selected_app: Option<Application>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub display: Option<DisplayInfo>,
    pub statistics: MediaStatistics,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub error: Option<MediaError>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum MediaEventKind {
    PhaseChanged {
        phase: MediaPhase,
    },
    PermissionRequired {
        permissions: Vec<PermissionCapability>,
    },
    HostReady {
        offer: MediaOffer,
    },
    HostActive {},
    PairingArmed {
        attempt_id: String,
    },
    PairingCompleted {
        attempt_id: String,
        success: bool,
        #[serde(deserialize_with = "crate::validation::required_option")]
        error: Option<MediaError>,
    },
    ApplicationSelected {
        app: Application,
    },
    ConnectionStarted {},
    FirstFramePresented {
        frame_index: u64,
        pts_us: u64,
        monotonic_us: u64,
    },
    Statistics {
        statistics: MediaStatistics,
    },
    OperationCompleted {
        operation: OperationSnapshot,
    },
    Error {
        error: MediaError,
    },
    Closed {
        reason: StopReason,
    },
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaEvent {
    pub schema_version: SchemaVersion,
    pub seq: u64,
    pub context: MediaContext,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub operation_id: Option<OperationId>,
    pub event: MediaEventKind,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct EventsRequest {
    pub schema_version: SchemaVersion,
    pub after_seq: u64,
    pub max: u32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct EventsResponse {
    pub schema_version: SchemaVersion,
    pub events: Vec<MediaEvent>,
    pub oldest_seq: u64,
    pub latest_seq: u64,
    pub next_after_seq: u64,
    pub gap: bool,
}
