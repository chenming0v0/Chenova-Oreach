// SPDX-License-Identifier: AGPL-3.0-only
use crate::{MediaError, MediaErrorCode, MediaResult, MediaStage};
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::{fmt, num::NonZeroU64};

pub const STREAM_SCHEMA_VERSION: u32 = 2;
pub const STREAM_DATAGRAM_HEADER_BYTES: usize = 18;
pub const STREAM_CHANGE_MAX_REQUESTS: usize = 256;
pub const STREAM_CHANGE_TOTAL_TIMEOUT_MS: u64 = 60_000;
pub const STREAM_PREPARE_PERMIT_MS: u64 = 20_000;
pub type StreamRevision = NonZeroU64;

/// 只用于独立 v2 文档，既有 SchemaVersion 继续只接受 1。
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct StreamSchemaVersion;

impl Serialize for StreamSchemaVersion {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_u32(STREAM_SCHEMA_VERSION)
    }
}

impl<'de> Deserialize<'de> for StreamSchemaVersion {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        match u32::deserialize(deserializer)? {
            STREAM_SCHEMA_VERSION => Ok(Self),
            _ => Err(serde::de::Error::custom(
                "流切换文档只接受 schema_version=2",
            )),
        }
    }
}

/// 请求及许可标识不承载凭据；同一请求重试必须复用原值。
#[derive(Clone, Debug, PartialEq, Eq, Hash, Serialize)]
#[serde(transparent)]
pub struct StreamRequestId(String);

impl StreamRequestId {
    pub fn new(value: String) -> MediaResult<Self> {
        if value.len() != 32
            || !value
                .bytes()
                .all(|value| value.is_ascii_digit() || (b'a'..=b'f').contains(&value))
        {
            return Err(stream_contract_error(
                "请求或许可标识必须为 32 位小写十六进制",
            ));
        }
        Ok(Self(value))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for StreamRequestId {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(&self.0)
    }
}

impl<'de> Deserialize<'de> for StreamRequestId {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Self::new(String::deserialize(deserializer)?).map_err(serde::de::Error::custom)
    }
}

/// 只反映批准建立时真实协商结果；默认值不启用新消息。
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum StreamControlProfile {
    #[default]
    Legacy,
    StreamV2,
}

impl StreamControlProfile {
    pub const fn version(self) -> u32 {
        match self {
            Self::Legacy => 1,
            Self::StreamV2 => 2,
        }
    }
}

pub(crate) fn stream_contract_error(detail: &str) -> MediaError {
    MediaError {
        code: MediaErrorCode::InvalidInput,
        stage: MediaStage::Request,
        detail: detail.into(),
        retryable: false,
        upstream_code: None,
    }
}
