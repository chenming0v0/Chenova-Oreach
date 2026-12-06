// SPDX-License-Identifier: AGPL-3.0-only
use super::{control::ControlMessage, failure};
use oreach_media_api::*;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Features {
    pub schema: String,
    pub version: StreamSchemaVersion,
    pub session_id: String,
    pub generation: Generation,
    pub wire_media_id: WireMediaId,
    pub role: MediaRole,
    pub features: BTreeMap<String, u32>,
}
impl Features {
    pub fn supports(&self, name: &str) -> bool {
        self.features.get(name) == Some(&2)
    }
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct DisplayCatalogFrame {
    pub schema: String,
    pub version: StreamSchemaVersion,
    pub session_id: String,
    pub generation: Generation,
    pub wire_media_id: WireMediaId,
    pub catalog: StreamDisplayCatalog,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Envelope {
    pub schema: String,
    pub version: StreamSchemaVersion,
    pub session_id: String,
    pub generation: Generation,
    pub wire_media_id: WireMediaId,
    pub request_id: StreamRequestId,
    pub from_stream_revision: StreamRevision,
    pub to_stream_revision: StreamRevision,
    pub body: Body,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum ResultStatus {
    Applied,
    Failed,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub(crate) enum Body {
    SetBitrate {
        budget_kbps: u32,
    },
    BitrateReply {
        budget_kbps: u32,
        result: super::bitrate::BitrateResult,
    },
    Prepare {
        options: StreamOptions,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        display_id: Option<String>,
    },
    Ready {
        permit_id: StreamRequestId,
        old_session_serial: StreamRevision,
        prepare_ttl_ms: u64,
    },
    Commit {
        permit_id: StreamRequestId,
        old_client_joined: bool,
    },
    Committed {
        permit_id: StreamRequestId,
        old_host_joined: bool,
        route_revision: StreamRevision,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        display: Option<DisplayInfo>,
    },
    Receipt {
        permit_id: StreamRequestId,
        host: HostStreamReceiptV2,
    },
    Result {
        permit_id: StreamRequestId,
        status: ResultStatus,
        missing_evidence: Vec<MissingStreamEvidence>,
        #[serde(deserialize_with = "required_option")]
        error: Option<StreamErrorV2>,
    },
    ResultAck {
        permit_id: StreamRequestId,
        status: ResultStatus,
    },
    Abort {
        #[serde(deserialize_with = "required_option")]
        permit_id: Option<StreamRequestId>,
        reason: StreamErrorCodeV2,
    },
    Aborted {
        #[serde(deserialize_with = "required_option")]
        permit_id: Option<StreamRequestId>,
        old_stream_usable: bool,
    },
    Rejected {
        code: StreamErrorCodeV2,
        detail: String,
    },
}
fn required_option<'de, D: serde::Deserializer<'de>, T: Deserialize<'de>>(
    d: D,
) -> Result<Option<T>, D::Error> {
    Option::<T>::deserialize(d)
}
impl Envelope {
    pub fn new(
        context: &MediaContext,
        request: &StreamChangeRequestV2,
        to: StreamRevision,
        body: Body,
    ) -> Self {
        Self {
            schema: "oreach.stream-control".into(),
            version: StreamSchemaVersion,
            session_id: context.session_id.clone(),
            generation: context.generation,
            wire_media_id: context.wire_media_id,
            request_id: request.request_id.clone(),
            from_stream_revision: request.expected_stream_revision,
            to_stream_revision: to,
            body,
        }
    }
    pub fn matches(&self, context: &MediaContext) -> bool {
        self.session_id == context.session_id
            && self.generation == context.generation
            && self.wire_media_id == context.wire_media_id
    }
    pub fn same_transaction(&self, other: &Self) -> bool {
        self.session_id == other.session_id
            && self.generation == other.generation
            && self.wire_media_id == other.wire_media_id
            && self.request_id == other.request_id
            && self.from_stream_revision == other.from_stream_revision
            && self.to_stream_revision == other.to_stream_revision
    }
    pub fn is_bitrate(&self) -> bool {
        matches!(
            self.body,
            Body::SetBitrate { .. } | Body::BitrateReply { .. }
        )
    }
    pub fn for_role(&self, role: MediaRole) -> bool {
        if self.is_bitrate() {
            return matches!(self.body, Body::SetBitrate { .. }) == (role == MediaRole::Host);
        }
        match role {
            MediaRole::Host => matches!(
                self.body,
                Body::Prepare { .. }
                    | Body::Commit { .. }
                    | Body::Result { .. }
                    | Body::Abort { .. }
            ),
            MediaRole::Client => !matches!(
                self.body,
                Body::Prepare { .. }
                    | Body::Commit { .. }
                    | Body::Result { .. }
                    | Body::Abort { .. }
            ),
        }
    }
}
pub(crate) fn decode(bytes: &[u8], profile: StreamControlProfile) -> MediaResult<ControlMessage> {
    let invalid = || {
        failure(
            MediaErrorCode::InvalidInput,
            MediaStage::Request,
            "媒体控制消息字段或版本无效",
        )
    };
    // Legacy 完全沿原严格解析器，不接收扩展试探。
    if profile == StreamControlProfile::Legacy {
        return serde_json::from_slice(bytes).map_err(|_| invalid());
    }
    let value: serde_json::Value = serde_json::from_slice(bytes).map_err(|_| invalid())?;
    match value.get("schema").and_then(|v| v.as_str()) {
        Some("oreach.media.features") => {
            let features: Features = serde_json::from_slice(bytes).map_err(|_| invalid())?;
            Ok(ControlMessage::Features(features))
        }
        Some("oreach.media.displays") => {
            let frame = serde_json::from_slice(bytes).map_err(|_| invalid())?;
            Ok(ControlMessage::Displays(frame))
        }
        Some("oreach.stream-control") => {
            let message: Envelope = serde_json::from_slice(bytes).map_err(|_| invalid())?;
            let valid_revision = if message.is_bitrate() {
                message.to_stream_revision == message.from_stream_revision
            } else {
                message.to_stream_revision > message.from_stream_revision
            };
            if !valid_revision {
                return Err(invalid());
            }
            if let Body::Prepare { options, .. } = &message.body {
                options.validate()?;
            }
            Ok(ControlMessage::Stream(message))
        }
        Some(_) => Err(invalid()),
        None => serde_json::from_slice(bytes).map_err(|_| invalid()),
    }
}
