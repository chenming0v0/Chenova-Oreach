// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    identity::Identity,
    protocol::random_id,
    wire::{Channel, Reader},
};
use crate::{tunnel::Runtime, Error, Result};
use oreach_media_api::{StreamRequestId, StreamSchemaVersion};
use serde::{Deserialize, Serialize};
use std::{
    sync::Arc,
    time::{Duration, Instant},
};
pub const STREAM_PORT: u16 = 46981;
const BUDGET: Duration = Duration::from_secs(2);
#[derive(Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
enum Bootstrap {
    Hello {
        schema: String,
        version: StreamSchemaVersion,
        nonce: StreamRequestId,
        control_versions: Vec<u32>,
    },
    Select {
        schema: String,
        version: StreamSchemaVersion,
        nonce: StreamRequestId,
        control_version: u32,
    },
}
pub(super) fn host(
    channel: &Arc<Channel>,
    reader: &mut Reader,
    runtime: Arc<Runtime>,
    generation: u64,
) -> Result<()> {
    let deadline = Instant::now() + BUDGET;
    let nonce = StreamRequestId::new(random_id()?).map_err(crate::media::request_error)?;
    send(
        channel,
        &Bootstrap::Hello {
            schema: "oreach.media.bootstrap".into(),
            version: StreamSchemaVersion,
            nonce: nonce.clone(),
            control_versions: vec![2],
        },
        deadline,
    )?;
    match reader.receive::<Bootstrap>(deadline.saturating_duration_since(Instant::now()))? {
        Bootstrap::Select {
            schema,
            nonce: received,
            control_version: 2,
            ..
        } if schema == "oreach.media.bootstrap" && received == nonce => {}
        _ => return Err(Error::invalid("媒体版本选择无效")),
    }
    // Socket 没有 remote_address；read 完成后才取得原生提供的真实 source。
    Identity::from_source(
        runtime,
        generation,
        &channel.socket()?.local_address,
        reader.source.ok_or_else(Error::unavailable)?,
    )?;
    if Instant::now() >= deadline {
        return Err(Error::timeout());
    }
    Ok(())
}
pub(super) fn client(
    channel: &Arc<Channel>,
    reader: &mut Reader,
    runtime: Arc<Runtime>,
    generation: u64,
    peer: &str,
) -> Result<()> {
    let deadline = Instant::now() + BUDGET;
    let nonce = match reader.receive::<Bootstrap>(BUDGET)? {
        Bootstrap::Hello {
            schema,
            nonce,
            control_versions,
            ..
        } if schema == "oreach.media.bootstrap" && control_versions == [2] => nonce,
        _ => return Err(Error::invalid("媒体版本问候无效")),
    };
    let identity = Identity::from_source(
        runtime,
        generation,
        &channel.socket()?.local_address,
        reader.source.ok_or_else(Error::unavailable)?,
    )?;
    if identity.peer_id != peer {
        return Err(Error::new("identity_changed", "版本问候来源不属于选定peer"));
    }
    send(
        channel,
        &Bootstrap::Select {
            schema: "oreach.media.bootstrap".into(),
            version: StreamSchemaVersion,
            nonce,
            control_version: 2,
        },
        deadline,
    )
}

// bootstrap 尚未进入批准/保活，只有本线程写入；沿原 u32BE/64KiB 帧并共享两秒截止。
fn send(channel: &Arc<Channel>, value: &Bootstrap, deadline: Instant) -> Result<()> {
    let body = serde_json::to_vec(value).map_err(|_| Error::invalid("bootstrap消息无效"))?;
    if body.is_empty() || body.len() > super::wire::MAX_FRAME {
        return Err(Error::invalid("bootstrap帧超限"));
    }
    let mut bytes = (body.len() as u32).to_be_bytes().to_vec();
    bytes.extend(body);
    let socket = channel.socket()?;
    let mut offset = 0;
    while offset < bytes.len() {
        if channel.stopped() || Instant::now() >= deadline {
            return Err(Error::timeout());
        }
        let budget = deadline
            .saturating_duration_since(Instant::now())
            .as_millis()
            .clamp(1, 100) as u32;
        match socket.write(&bytes[offset..], None, budget, Some(channel.token())) {
            Ok(0) => return Err(Error::new("transport_closed", "bootstrap连接已关闭")),
            Ok(n) => offset += n,
            Err(e) => {
                offset += e.transferred;
                if e.code != "timeout" {
                    return Err(super::wire::error(e));
                }
            }
        }
    }
    if Instant::now() >= deadline {
        return Err(Error::timeout());
    }
    Ok(())
}
