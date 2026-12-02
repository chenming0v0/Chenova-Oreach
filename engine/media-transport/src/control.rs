// SPDX-License-Identifier: AGPL-3.0-only
use crate::{error::error, runtime::IO_BUDGET};
use oreach_media_api::{
    MediaChannel, MediaContext, MediaErrorCode as Code, MediaResult, SchemaVersion,
    StreamControlProfile, StreamRevision, TcpRouteHeader, WireMediaId,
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
    Ok(frame_header(json))
}
fn frame_header(json: Vec<u8>) -> Vec<u8> {
    let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
    bytes.extend(json);
    bytes
}
pub(crate) fn tcp_header_for(
    context: &MediaContext,
    channel: MediaChannel,
    profile: StreamControlProfile,
    revision: StreamRevision,
) -> MediaResult<Vec<u8>> {
    if profile == StreamControlProfile::Legacy {
        return tcp_header(context, channel);
    }
    if channel.is_datagram() {
        return Err(error(Code::InvalidInput, "TCP头不能指定UDP通道"));
    }
    let header = serde_json::json!({
        "schema_version": 2,
        "media_id": context.wire_media_id,
        "generation": context.generation,
        "stream_revision": revision,
        "channel": channel,
    });
    let json =
        serde_json::to_vec(&header).map_err(|_| error(Code::InvalidInput, "v2 TCP头序列化失败"))?;
    Ok(frame_header(json))
}
pub(crate) struct StreamTcpHeader {
    pub header: TcpRouteHeader,
    pub revision: StreamRevision,
}
/// 独立读取 v2；原 v1 仍直接使用冻结类型的严格反序列化。
pub(crate) fn read_header_for(
    profile: StreamControlProfile,
    read: impl FnMut() -> MediaResult<Option<Vec<u8>>>,
) -> MediaResult<(StreamTcpHeader, Vec<u8>)> {
    if profile == StreamControlProfile::Legacy {
        return read_header(read).map(|(header, pending)| {
            (
                StreamTcpHeader {
                    header,
                    revision: NonZeroU64::new(1).unwrap(),
                },
                pending,
            )
        });
    }
    let (json, pending) = read_json(read)?;
    let invalid = || error(Code::InvalidInput, "v2 TCP头不符合独立严格合同");
    let value: serde_json::Value = serde_json::from_slice(&json).map_err(|_| invalid())?;
    let fields = value.as_object().ok_or_else(invalid)?;
    let names = [
        "schema_version",
        "media_id",
        "generation",
        "stream_revision",
        "channel",
    ];
    if fields.len() != names.len()
        || !names.iter().all(|name| fields.contains_key(*name))
        || fields["schema_version"].as_u64() != Some(2)
    {
        return Err(invalid());
    }
    // Value 会合并重复键；按原始 JSON 逐字段计数，保持与 v1 的重复字段拒绝语义一致。
    let mut rest = json.as_slice().trim_ascii_start();
    rest = rest.strip_prefix(b"{").ok_or_else(invalid)?;
    let mut seen = std::collections::BTreeSet::new();
    loop {
        rest = rest.trim_ascii_start();
        if rest.starts_with(b"}") {
            break;
        }
        let mut key = serde_json::Deserializer::from_slice(rest).into_iter::<String>();
        let name = key.next().ok_or_else(invalid)?.map_err(|_| invalid())?;
        rest = &rest[key.byte_offset()..];
        if !seen.insert(name) {
            return Err(invalid());
        }
        rest = rest
            .trim_ascii_start()
            .strip_prefix(b":")
            .ok_or_else(invalid)?;
        let mut field = serde_json::Deserializer::from_slice(rest).into_iter::<serde_json::Value>();
        field.next().ok_or_else(invalid)?.map_err(|_| invalid())?;
        rest = rest[field.byte_offset()..].trim_ascii_start();
        if let Some(tail) = rest.strip_prefix(b",") {
            rest = tail;
        } else {
            break;
        }
    }
    let revision = fields["stream_revision"]
        .as_u64()
        .and_then(NonZeroU64::new)
        .ok_or_else(invalid)?;
    let header = serde_json::from_value::<TcpRouteHeader>(serde_json::json!({
        "schema_version": 1,
        "media_id": fields["media_id"],
        "generation": fields["generation"],
        "channel": fields["channel"],
    }))
    .map_err(|_| invalid())?;
    Ok((StreamTcpHeader { header, revision }, pending))
}
/// 允许头跨多次读取或与首段TLS/RTSP数据合并；返回未经修改的尾部。
pub(crate) fn read_header(
    read: impl FnMut() -> MediaResult<Option<Vec<u8>>>,
) -> MediaResult<(TcpRouteHeader, Vec<u8>)> {
    let (json, pending) = read_json(read)?;
    let header = serde_json::from_slice(&json)
        .map_err(|_| error(Code::InvalidInput, "TCP路由头不符合冻结合同"))?;
    Ok((header, pending))
}
fn read_json(
    mut read: impl FnMut() -> MediaResult<Option<Vec<u8>>>,
) -> MediaResult<(Vec<u8>, Vec<u8>)> {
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
                let pending = bytes.split_off(4 + len);
                return Ok((bytes.split_off(4), pending));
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
pub(crate) fn encode_packet(
    id: WireMediaId,
    channel: MediaChannel,
    profile: StreamControlProfile,
    revision: StreamRevision,
    bytes: &[u8],
) -> Vec<u8> {
    if profile == StreamControlProfile::Legacy {
        return encode_datagram(id, channel, bytes);
    }
    let mut result = Vec::with_capacity(18 + bytes.len());
    result.extend([2, channel.wire_id()]);
    result.extend(id.0.get().to_be_bytes());
    result.extend(revision.get().to_be_bytes());
    result.extend(bytes);
    result
}
pub(crate) fn decode_datagram(bytes: &[u8]) -> MediaResult<(WireMediaId, MediaChannel, &[u8])> {
    if bytes.len() < 10 || bytes[0] != 1 {
        return Err(error(Code::InvalidInput, "DATAGRAM版本或长度无效"));
    }
    let (id, channel) = datagram_identity(bytes)?;
    Ok((id, channel, &bytes[10..]))
}
pub(crate) struct Datagram<'a> {
    pub profile: StreamControlProfile,
    pub id: WireMediaId,
    pub channel: MediaChannel,
    pub revision: StreamRevision,
    pub payload: &'a [u8],
}
pub(crate) fn decode_packet(bytes: &[u8]) -> MediaResult<Datagram<'_>> {
    if bytes.first() == Some(&1) {
        let (id, channel, payload) = decode_datagram(bytes)?;
        return Ok(Datagram {
            profile: StreamControlProfile::Legacy,
            id,
            channel,
            revision: NonZeroU64::new(1).unwrap(),
            payload,
        });
    }
    if bytes.len() < 18 || bytes[0] != 2 {
        return Err(error(Code::InvalidInput, "v2 DATAGRAM版本或长度无效"));
    }
    let (id, channel) = datagram_identity(bytes)?;
    let revision = NonZeroU64::new(u64::from_be_bytes(
        bytes[10..18].try_into().expect("固定长度"),
    ))
    .ok_or_else(|| error(Code::InvalidInput, "DATAGRAM流代次无效"))?;
    Ok(Datagram {
        profile: StreamControlProfile::StreamV2,
        id,
        channel,
        revision,
        payload: &bytes[18..],
    })
}
fn datagram_identity(bytes: &[u8]) -> MediaResult<(WireMediaId, MediaChannel)> {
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
    Ok((WireMediaId(id), channel))
}
