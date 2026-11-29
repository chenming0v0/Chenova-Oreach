// SPDX-License-Identifier: AGPL-3.0-only
use crate::{error::error, runtime::IO_BUDGET};
use oreach_media_api::{
    MediaChannel, MediaContext, MediaErrorCode as Code, MediaResult, SchemaVersion, TcpRouteHeader,
    WireMediaId,
};
use std::{num::NonZeroU64, time::Instant};

pub(crate) fn tcp_header(context: &MediaContext, channel: MediaChannel) -> MediaResult<Vec<u8>> {
    let header = TcpRouteHeader {
        schema_version: SchemaVersion,
        media_id: context.wire_media_id,
        generation: context.generation,
        channel,
    };
    header.validate_for(context)?;
    let json =
        serde_json::to_vec(&header).map_err(|_| error(Code::InvalidInput, "TCP头序列化失败"))?;
    let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
    bytes.extend(json);
    Ok(bytes)
}
/// 允许头跨多次读取或与首段TLS/RTSP数据合并；返回未经修改的尾部。
pub(crate) fn read_header(
    mut read: impl FnMut() -> MediaResult<Option<Vec<u8>>>,
) -> MediaResult<(TcpRouteHeader, Vec<u8>)> {
    let start = Instant::now();
    let mut bytes = Vec::new();
    loop {
        if start.elapsed() >= IO_BUDGET {
            return Err(error(Code::Timeout, "TCP路由头超时"));
        }
        if bytes.len() >= 4 {
            let len = u32::from_be_bytes(bytes[..4].try_into().expect("固定长度")) as usize;
            if !(1..=1024).contains(&len) {
                return Err(error(Code::InvalidInput, "TCP路由头长度必须为1..1024"));
            }
            if bytes.len() >= 4 + len {
                let header = serde_json::from_slice(&bytes[4..4 + len])
                    .map_err(|_| error(Code::InvalidInput, "TCP路由头不符合冻结合同"))?;
                return Ok((header, bytes.split_off(4 + len)));
            }
        }
        match read() {
            Ok(Some(chunk)) => bytes.extend(chunk),
            Ok(None) => return Err(error(Code::TransportClosed, "TCP路由头未完整接收")),
            Err(err) if err.code == Code::Timeout => continue,
            Err(err) => return Err(err),
        }
    }
}
pub(crate) fn encode_datagram(id: WireMediaId, channel: MediaChannel, bytes: &[u8]) -> Vec<u8> {
    let mut result = Vec::with_capacity(10 + bytes.len());
    result.extend([1, channel.wire_id()]);
    result.extend(id.0.get().to_be_bytes());
    result.extend(bytes);
    result
}
pub(crate) fn decode_datagram(bytes: &[u8]) -> MediaResult<(WireMediaId, MediaChannel, &[u8])> {
    if bytes.len() < 10 || bytes[0] != 1 {
        return Err(error(Code::InvalidInput, "DATAGRAM版本或长度无效"));
    }
    let channel = match bytes[1] {
        3 => MediaChannel::Video,
        4 => MediaChannel::Control,
        5 => MediaChannel::Audio,
        _ => return Err(error(Code::InvalidInput, "DATAGRAM通道无效")),
    };
    let id = NonZeroU64::new(u64::from_be_bytes(
        bytes[2..10].try_into().expect("固定长度"),
    ))
    .ok_or_else(|| error(Code::InvalidInput, "DATAGRAM媒体ID无效"))?;
    Ok((WireMediaId(id), channel, &bytes[10..]))
}
