// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_models.py 生成；修改字段表后重新生成。
use crate::*;
use serde::{Deserialize, Serialize};

pub use crate::validation::{SchemaVersion, SecretPin};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct MediaSessionId(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct WireMediaId(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct SurfaceId(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct CaptureId(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct PlatformToken(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct OperationId(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct RouteId(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
#[repr(transparent)]
pub struct Generation(pub std::num::NonZeroU64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaRole {
    Host,
    Client,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum VideoCodec {
    H264,
    Hevc,
    Av1,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AudioMode {
    Muted,
    Stereo,
    Surround51,
    Surround71,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RouteKind {
    Quic,
    Tailnet,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaChannel {
    Http,
    Https,
    Rtsp,
    Video,
    Control,
    Audio,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StopReason {
    User,
    Cancelled,
    PeerClosed,
    TransportLost,
    SurfaceLost,
    CaptureRevoked,
    Shutdown,
    Failed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaStage {
    Request,
    Authorization,
    Permission,
    HostPrepare,
    Route,
    Pairing,
    AppList,
    Launch,
    Negotiation,
    Decode,
    Present,
    Audio,
    Input,
    Stop,
    Registry,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaErrorCode {
    InvalidInput,
    Unsupported,
    Busy,
    Unauthorized,
    StaleGeneration,
    StaleHandle,
    InvalidState,
    PermissionDenied,
    PermissionRequired,
    CaptureUnavailable,
    DecoderUnavailable,
    AudioUnavailable,
    PortInUse,
    MtuUnsupported,
    PairingFailed,
    PairingCancelled,
    PairingAmbiguous,
    CertificateChanged,
    AppNotFound,
    Timeout,
    Cancelled,
    TransportClosed,
    QueueFull,
    NativeFailure,
    Io,
    Internal,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaError {
    pub code: MediaErrorCode,
    pub stage: MediaStage,
    pub detail: String,
    pub retryable: bool,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub upstream_code: Option<i32>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LeaseDescriptor {
    pub id: String,
    pub peer_device_id: String,
    pub generation: Generation,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaContext {
    pub media_id: MediaSessionId,
    pub wire_media_id: WireMediaId,
    pub session_id: String,
    pub generation: Generation,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ChannelPorts {
    pub http: u16,
    pub https: u16,
    pub rtsp: u16,
    pub video: u16,
    pub control: u16,
    pub audio: u16,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LocalGameStreamEndpoint {
    pub schema_version: SchemaVersion,
    pub address: std::net::IpAddr,
    pub base_port: u16,
    pub ports: ChannelPorts,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamOptions {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bitrate_kbps: u32,
    pub codec: VideoCodec,
    pub bit_depth: u8,
    pub hdr: bool,
    pub audio: AudioMode,
    pub packet_size: u32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HostOptions {
    pub display_id: String,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub capture_id: Option<CaptureId>,
    pub audio: AudioMode,
    pub allow_input: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Application {
    pub app_id: u32,
    pub app_name: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AppSelection {
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub app_id: Option<u32>,
    pub app_name: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaOffer {
    pub schema_version: SchemaVersion,
    pub media_id: WireMediaId,
    pub session_id: String,
    pub generation: Generation,
    pub role: MediaRole,
    pub protocol: String,
    pub base_port: u16,
    pub server_certificate_sha256: String,
    pub app: AppSelection,
    pub display: DisplayInfo,
    pub codecs: Vec<CodecCapability>,
    pub input: InputCapabilities,
    pub audio: AudioCapabilities,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HostPrepared {
    pub schema_version: SchemaVersion,
    pub context: MediaContext,
    pub endpoint: LocalGameStreamEndpoint,
    pub offer: MediaOffer,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RouteDescriptor {
    pub schema_version: SchemaVersion,
    pub route_id: RouteId,
    pub context: MediaContext,
    pub kind: RouteKind,
    pub endpoint: LocalGameStreamEndpoint,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub max_datagram_size: Option<u32>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RouteOpenRequest {
    pub context: MediaContext,
    pub role: MediaRole,
    pub kind: RouteKind,
    pub offer: MediaOffer,
    pub local_endpoint: LocalGameStreamEndpoint,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TcpRouteHeader {
    pub schema_version: SchemaVersion,
    pub media_id: WireMediaId,
    pub generation: Generation,
    pub channel: MediaChannel,
}
