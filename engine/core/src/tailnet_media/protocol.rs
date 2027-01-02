// SPDX-License-Identifier: AGPL-3.0-only
use crate::{Error, Result};
use oreach_media_api::{Generation, SchemaVersion};
use rand_core::{OsRng, RngCore};
use serde::{Deserialize, Serialize};

pub const DEFAULT_PORT: u16 = 46980;
pub(crate) const APPROVAL_SECONDS: u64 = 60;
pub(crate) const LIVE_SECONDS: u64 = 40;
pub(crate) const MAX_SECONDS: u64 = 8 * 3600;
// tsnet用户态UDP完整载荷容量；不冒充公网QUIC PMTU测量。
pub(crate) const DATAGRAM_CAP: usize = 65507;
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Context {
    pub schema_version: SchemaVersion,
    pub session_id: String,
    pub client_epoch: String,
    pub host_epoch: String,
    pub generation: Generation,
    pub max_datagram_size: usize,
}
#[derive(Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub(crate) enum Message {
    // 独立的只读身份查询，不进入媒体申请、批准或租约状态机。
    IdentifyDeviceV1 {
        challenge: String,
    },
    Request {
        schema_version: SchemaVersion,
        session_id: String,
        client_epoch: String,
        requested_grant: String,
    },
    Pending {
        context: Context,
    },
    Accept {
        context: Context,
    },
    Confirm {
        context: Context,
    },
    Ready {
        context: Context,
    },
    Reject {
        code: String,
    },
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Heartbeat {
    pub tailnet_lease: SchemaVersion,
    pub context: Context,
    pub sequence: u64,
    pub acknowledged: u64,
}
pub(crate) fn random_id() -> Result<String> {
    let mut bytes = [0; 16];
    OsRng.try_fill_bytes(&mut bytes).map_err(|_| Error::io())?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}
pub(crate) fn valid_id(id: &str) -> bool {
    id.len() == 32
        && id
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
