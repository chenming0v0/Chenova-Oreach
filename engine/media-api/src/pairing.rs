// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_models.py 生成；修改字段表后重新生成。
use crate::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AttemptKey {
    pub media_id: MediaSessionId,
    pub generation: Generation,
    pub attempt_id: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PairingPin {
    pub schema_version: SchemaVersion,
    pub media_id: MediaSessionId,
    pub generation: Generation,
    pub attempt_id: String,
    pub pin: SecretPin,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PairPrepare {
    pub client_unique_id: String,
    pub client_name: String,
    pub pin: SecretPin,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum PairingPayload {
    Prepare {
        request: PairPrepare,
    },
    Armed {
    },
    Completed {
        success: bool,
        #[serde(deserialize_with = "crate::validation::required_option")]
        error: Option<MediaError>,
    },
    Cancel {
        reason: StopReason,
    },
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PairingMessage {
    pub schema_version: SchemaVersion,
    pub session_id: String,
    pub media_id: WireMediaId,
    pub generation: Generation,
    pub attempt_id: String,
    pub payload: PairingPayload,
}
