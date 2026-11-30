// SPDX-License-Identifier: AGPL-3.0-only
use super::{decode, hex_bytes, number, text};
use crate::{coordination::ApprovedContext, Error, Result};
use ornova::{invite::Candidate, DeviceTransportIdentity};
use serde_json::Value;
use std::net::{IpAddr, SocketAddr, UdpSocket};

pub(super) struct Materials {
    pub approved: ApprovedContext,
    pub initiator_key: [u8; 32],
    pub initiator_transport: DeviceTransportIdentity,
    pub initiator_candidates: Vec<SocketAddr>,
}
pub(super) fn peer(v: &Value) -> Result<[u8; 32]> {
    if v["identity_key"]["algorithm"] != "Ed25519" {
        return Err(Error::new("identity_changed", "对端公钥算法无效"));
    }
    let key = decode::<32>(text(&v["identity_key"], "public_key")?)?;
    if text(v, "device_id")? != ornova::identity::hex(&ornova::identity::device_id(&key)) {
        return Err(Error::new("identity_changed", "对端公钥与设备ID不匹配"));
    }
    Ok(key)
}
pub(super) fn validate(
    v: &Value,
    local: &ornova::Identity,
    target: bool,
    expected: &[u8; 32],
    grant: super::SessionGrant,
    time: u64,
) -> Result<()> {
    if v["wire_version"] != ornova::PROTOCOL || v["requested_grant"] != grant.as_str() {
        return Err(Error::new("permission_denied", "协调协议或权限不匹配"));
    }
    let (me, other) = if target {
        ("target", "initiator")
    } else {
        ("initiator", "target")
    };
    if peer(&v[me])? != local.public_key() || &peer(&v[other])? != expected {
        return Err(Error::new("identity_changed", "协调参与者不匹配"));
    }
    if number(v, "expires_at")? > time + 120 {
        return Err(Error::new("permission_denied", "协调授权期限超过120秒合同"));
    }
    if number(v, "expires_at")? <= time {
        return Err(Error::new("session_expired", "协调会话已到期"));
    }
    if !matches!(text(v, "state")?, "pending" | "accepted") {
        return Err(Error::new("authorization_denied", "对端已拒绝或关闭会话"));
    }
    if v["state"] == "accepted" {
        let coordination = coordination_expiry(v)?;
        if coordination <= time || coordination > time + 120 {
            return Err(Error::new("session_expired", "固定协调窗口已关闭"));
        }
        super::lease_state::MediaLease::parse(v, time)?;
    }
    Ok(())
}
pub(super) fn coordination_expiry(v: &Value) -> Result<u64> {
    if v.get("coordination_expires_at").is_some() {
        number(v, "coordination_expires_at")
    } else if v.get("media_lease").is_none() {
        number(v, "expires_at")
    } else {
        Err(Error::new("invalid_response", "媒体租约缺少固定协调截止"))
    }
}
#[cfg(test)]
pub(super) fn materials(
    v: &Value,
    grant: super::SessionGrant,
    time: u64,
) -> Result<Option<Materials>> {
    materials_for_path(v, grant, time, false)
}
pub(super) fn materials_for_path(
    v: &Value,
    grant: super::SessionGrant,
    time: u64,
    relay: bool,
) -> Result<Option<Materials>> {
    grant.check(v)?;
    if relay && grant != super::SessionGrant::MediaSession {
        return Err(Error::new("permission_denied", "诊断不可使用媒体中继"));
    }
    if v["state"] != "accepted" {
        return Ok(None);
    }
    let expiry = number(v, "expires_at")?.min(coordination_expiry(v)?);
    let admission = &v["admission"];
    if admission.is_null() {
        return Err(Error::new("session_expired", "准入凭据已过期"));
    }
    let until = number(admission, "expires_at")?;
    if until <= time || until > expiry || until > coordination_expiry(v)?.saturating_sub(60) {
        return Err(Error::new("session_expired", "准入凭据已过期"));
    }
    let sets = v["candidate_sets"]
        .as_array()
        .ok_or_else(|| Error::invalid("缺少候选集合"))?;
    if sets.len() > 2 {
        return Err(Error::invalid("候选集合过多"));
    }
    let mut a = None;
    let mut b = None;
    for set in sets {
        let slot = if set["device_id"] == v["initiator"]["device_id"] {
            &mut a
        } else if set["device_id"] == v["target"]["device_id"] {
            &mut b
        } else {
            return Err(Error::new("permission_denied", "候选不属于会话参与者"));
        };
        if slot.is_some() {
            return Err(Error::invalid("重复候选集合"));
        }
        *slot = Some(set);
    }
    let (Some(a), Some(b)) = (a, b) else {
        return Ok(None);
    };
    let a_key = peer(&v["initiator"])?;
    let b_key = peer(&v["target"])?;
    let (a_cert, a_candidates, a_ttl) = candidate_set(a, a_key, expiry, time, relay)?;
    let (b_cert, b_candidates, b_ttl) = candidate_set(b, b_key, expiry, time, relay)?;
    if a_candidates.is_empty() || b_candidates.is_empty() {
        return Ok(None);
    }
    Ok(Some(Materials {
        approved: ApprovedContext {
            grant: grant.transport(),
            context_id: hex_bytes::<16>(text(admission, "context_id")?)?,
            admission_secret: decode::<32>(text(admission, "admission_secret")?)?,
            expires_at: until.min(a_ttl).min(b_ttl),
            session_id: hex_bytes::<16>(text(v, "session_id")?)?,
            responder_public_key: b_key,
            responder_transport_identity: b_cert,
            responder_candidates: b_candidates,
        },
        initiator_key: a_key,
        initiator_transport: a_cert,
        initiator_candidates: a_candidates.iter().map(Candidate::address).collect(),
    }))
}
fn candidate_set(
    v: &Value,
    key: [u8; 32],
    expiry: u64,
    time: u64,
    relay: bool,
) -> Result<(DeviceTransportIdentity, Vec<Candidate>, u64)> {
    if !(1..=2147483647).contains(&number(v, "candidate_generation")?) {
        return Err(Error::invalid("候选代数无效"));
    }
    let cert: DeviceTransportIdentity = serde_json::from_value(v["transport_identity"].clone())
        .map_err(|_| Error::invalid("传输证书无效"))?;
    cert.peer_trust(key).map_err(oreach_mini_backend::failure)?;
    let values = v["candidates"]
        .as_array()
        .ok_or_else(|| Error::invalid("候选无效"))?;
    if values.len() > 8 {
        return Err(Error::invalid("候选数量超限"));
    }
    let mut candidates = Vec::new();
    let mut ttl = expiry;
    for c in values {
        let expires = number(c, "expires_at")?;
        if expires <= time {
            continue;
        }
        if expires > expiry
            || expires > time + 60
            || c["transport"] != "udp"
            || !matches!(text(c, "kind")?, "host" | "srflx" | "relay")
        {
            return Err(Error::invalid("候选期限或类型无效"));
        }
        let ip: IpAddr = text(c, "address")?
            .parse()
            .map_err(|_| Error::invalid("候选须为IP"))?;
        let port = u16::try_from(number(c, "port")?).map_err(|_| Error::invalid("端口无效"))?;
        if ip.is_unspecified() || ip.is_multicast() || port == 0 {
            return Err(Error::invalid("候选地址无效"));
        }
        if (c["kind"] == "relay") != relay {
            continue;
        }
        if relay && !ip.is_ipv4() {
            return Err(Error::invalid("当前TURN仅支持IPv4"));
        }
        candidates.push(Candidate {
            kind: text(c, "kind")?.into(),
            family: if ip.is_ipv4() { 4 } else { 6 },
            ip,
            port,
        });
        ttl = ttl.min(expires);
    }
    Ok((cert, candidates, ttl))
}
pub(super) fn socket(bind: &str, advertise: Option<&str>) -> Result<(UdpSocket, SocketAddr)> {
    let bind: SocketAddr = bind.parse().map_err(|_| Error::invalid("监听地址无效"))?;
    let socket = UdpSocket::bind(bind).map_err(|_| Error::io())?;
    let ip = if let Some(ip) = advertise {
        ip.parse::<IpAddr>()
            .map_err(|_| Error::invalid("发布地址无效"))?
    } else if !bind.ip().is_unspecified() {
        bind.ip()
    } else {
        let probe = UdpSocket::bind(SocketAddr::new(bind.ip(), 0)).map_err(|_| Error::io())?;
        probe
            .connect(if bind.is_ipv4() {
                "192.0.2.1:9"
            } else {
                "[2001:db8::1]:9"
            })
            .map_err(|_| Error::invalid("无法选择网卡，请指定发布地址"))?;
        probe.local_addr().map_err(|_| Error::io())?.ip()
    };
    if ip.is_unspecified()
        || ip.is_multicast()
        || ip.is_ipv4() != bind.is_ipv4()
        || (!bind.ip().is_unspecified() && bind.ip() != ip)
    {
        return Err(Error::invalid("发布地址须属于监听地址族与网卡"));
    }
    let addr = SocketAddr::new(ip, socket.local_addr().map_err(|_| Error::io())?.port());
    Ok((socket, addr))
}
