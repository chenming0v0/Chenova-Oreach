// SPDX-License-Identifier: AGPL-3.0-only
use super::super::{lease_state::ServerClock, number, text, Profile};
use crate::{Error, Result};
use ornova::transport::relay::{TurnConfig, MAX_QUIC_UDP};
use serde_json::Value;
use std::{net::SocketAddr, sync::atomic::AtomicBool};
use zeroize::Zeroizing;

struct SecretResponse(Value);
impl Drop for SecretResponse {
    fn drop(&mut self) {
        super::super::wipe_json(&mut self.0);
    }
}
pub(super) fn source_supports_turn(source_kind: &str, capabilities: &Value) -> bool {
    matches!(source_kind, "self_hosted" | "official") && capabilities["features"]["relay"] == true
}
pub(super) fn fetch(
    p: &Profile,
    session: &Value,
    clock: ServerClock,
    cancel: &AtomicBool,
) -> Result<TurnConfig> {
    if !source_supports_turn(&p.source_kind, &p.capabilities) {
        return Err(Error::new(
            "relay_unavailable",
            "此已登录实例没有标准TURN能力",
        ));
    }
    p.check()?;
    let configuration = p.api_cancel("GET", "/v0/relay/config", None, None, cancel)?;
    let id = text(session, "session_id")?;
    let response = p.api_cancel(
        "PUT",
        &format!("/v0/sessions/{id}/relay"),
        Some(serde_json::json!({"expected_grant":"media_session"})),
        None,
        cancel,
    )?;
    p.check()?;
    parse(
        response,
        &configuration,
        session,
        text(&p.device, "device_id")?,
        clock,
    )
}
pub(in crate::control_plane) fn parse(
    raw: Value,
    configuration: &Value,
    session: &Value,
    device: &str,
    clock: ServerClock,
) -> Result<TurnConfig> {
    let server = configuration_server(configuration)?;
    let mut response = SecretResponse(raw);
    validate(&response.0, session, device, clock.upper())?;
    if response.0["urls"] != configuration["urls"] || response.0["realm"] != configuration["realm"]
    {
        return Err(Error::new(
            "identity_changed",
            "TURN凭据与已验证实例配置不符",
        ));
    }
    let credential_deadline = clock.deadline(
        number(&response.0, "credential_expires_at")?.min(number(session, "expires_at")?),
    )?;
    let session_deadline = clock
        .deadline(number(session, "expires_at")?.min(number(&response.0, "session_expires_at")?))?;
    let username = secret(&mut response.0, "username")?;
    let password = secret(&mut response.0, "password")?;
    Ok(TurnConfig {
        server,
        bind: "0.0.0.0:0".parse().unwrap(),
        username,
        password,
        realm: "onexus".into(),
        credential_deadline,
        session_deadline,
        max_peer_udp_payload: MAX_QUIC_UDP,
        relay_dont_fragment: true,
    })
}
fn secret(v: &mut Value, key: &str) -> Result<Zeroizing<String>> {
    match v[key].take() {
        Value::String(v) => Ok(Zeroizing::new(v)),
        _ => Err(Error::new("invalid_response", "TURN凭据字段无效")),
    }
}
pub(in crate::control_plane) fn configuration_server(v: &Value) -> Result<SocketAddr> {
    if v["enabled"] != true
        || v["protocol"] != "turn"
        || v["transport"] != "udp"
        || v["realm"] != "onexus"
        || v["peer_policy"] != "public_ipv4_only"
        || v["allocation_lifetime_seconds"] != 600
    {
        return Err(Error::new(
            "relay_unavailable",
            "实例未启用兼容的TURN UDP配置",
        ));
    }
    if v["max_peer_udp_payload"].as_u64().unwrap_or(0) < MAX_QUIC_UDP as u64
        || v["dont_fragment"] != true
    {
        return Err(Error::new(
            "mtu_unsupported",
            "TURN须承载1452字节QUIC UDP并在全部出口禁用IP分片",
        ));
    }
    let urls = v["urls"]
        .as_array()
        .filter(|v| v.len() == 1)
        .ok_or_else(|| Error::invalid("TURN地址数量无效"))?;
    let url = urls[0]
        .as_str()
        .ok_or_else(|| Error::invalid("TURN地址类型无效"))?;
    let address = url
        .strip_prefix("turn:")
        .and_then(|s| s.strip_suffix("?transport=udp"))
        .ok_or_else(|| Error::invalid("只支持标准TURN UDP地址"))?;
    let socket: SocketAddr = address
        .parse()
        .map_err(|_| Error::invalid("TURN地址须为IPv4字面量及端口"))?;
    if !socket.is_ipv4()
        || socket.port() == 0
        || socket.ip().is_unspecified()
        || socket.ip().is_multicast()
    {
        return Err(Error::invalid("TURN地址无效"));
    }
    Ok(socket)
}
pub(super) fn validate(v: &Value, session: &Value, device: &str, time: u64) -> Result<()> {
    if session["state"] != "accepted"
        || session["requested_grant"] != "media_session"
        || session["media_lease"].is_null()
        || v["session_id"] != session["session_id"]
        || v["device_id"] != device
        || v["requested_grant"] != "media_session"
        || (session["route_kind"] != "sponsored"
            && v["session_expires_at"] != session["expires_at"])
        || v["refresh_after_seconds"] != 30
        || v["allocation_lifetime_seconds"] != 600
        || v["realm"] != "onexus"
        || ![
            &session["initiator"]["device_id"],
            &session["target"]["device_id"],
        ]
        .iter()
        .any(|v| v.as_str() == Some(device))
    {
        return Err(Error::new(
            "authorization_denied",
            "TURN凭据未绑定当前已批准媒体及本设备",
        ));
    }
    let expires = number(v, "credential_expires_at")?;
    if expires <= time
        || expires > time + 60
        || expires > number(v, "session_expires_at")?
        || time >= number(session, "expires_at")?
    {
        return Err(Error::new("session_expired", "TURN分配准入已到期"));
    }
    super::super::hex_bytes::<16>(text(v, "username")?)?;
    super::super::decode::<32>(text(v, "password")?)?;
    Ok(())
}
