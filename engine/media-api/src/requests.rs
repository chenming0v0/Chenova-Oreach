// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_models.py 生成；修改字段表后重新生成。
use crate::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct VersionRequest {
    pub schema_version: SchemaVersion,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HostPrepareRequest {
    pub schema_version: SchemaVersion,
    pub session_id: String,
    pub generation: Generation,
    pub options: HostOptions,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ClientStartRequest {
    pub schema_version: SchemaVersion,
    pub session_id: String,
    pub generation: Generation,
    pub offer: MediaOffer,
    pub surface_id: SurfaceId,
    pub options: StreamOptions,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaTarget {
    pub schema_version: SchemaVersion,
    pub media_id: MediaSessionId,
    pub generation: Generation,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CancelRequest {
    pub schema_version: SchemaVersion,
    pub operation_id: OperationId,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct OperationAccepted {
    pub schema_version: SchemaVersion,
    pub operation_id: OperationId,
    pub media_id: MediaSessionId,
    pub generation: Generation,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct OperationReceipt {
    pub schema_version: SchemaVersion,
    pub operation_id: OperationId,
    pub media_id: MediaSessionId,
    pub generation: Generation,
    pub state: OperationState,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RequestFailure {
    pub schema_version: SchemaVersion,
    pub error: MediaError,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NativeClientConfiguration {
    pub schema_version: SchemaVersion,
    pub context: MediaContext,
    pub endpoint: LocalGameStreamEndpoint,
    pub offer: MediaOffer,
    pub options: StreamOptions,
    pub client_unique_id: String,
    pub secret_namespace: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NativePairRequest {
    pub schema_version: SchemaVersion,
    pub attempt: AttemptKey,
    pub client_unique_id: String,
    pub client_name: String,
    pub pin: SecretPin,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ListAppsResponse {
    pub schema_version: SchemaVersion,
    pub apps: Vec<Application>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NativeLaunchRequest {
    pub schema_version: SchemaVersion,
    pub app: Application,
    pub resume: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NativeHostPrepare {
    pub schema_version: SchemaVersion,
    pub context: MediaContext,
    pub endpoint: LocalGameStreamEndpoint,
    pub options: HostOptions,
    pub private_state_dir: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NativeHostArm {
    pub schema_version: SchemaVersion,
    pub attempt: AttemptKey,
    pub request: PairPrepare,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NativeAttemptRequest {
    pub schema_version: SchemaVersion,
    pub attempt: AttemptKey,
}
