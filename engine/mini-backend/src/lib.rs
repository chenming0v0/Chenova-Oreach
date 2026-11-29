// SPDX-License-Identifier: AGPL-3.0-only
//! 仅封装 Ornova 的直连监听和邀请元数据，不实现第二套握手。
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ornova::{DirectListener, DirectSession, Identity};
use serde::Deserialize;
use std::net::{IpAddr, SocketAddr};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use zeroize::Zeroizing;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    InvalidInput,
    IdentityChanged,
    InvitationExpired,
    Timeout,
    Unavailable,
    Unsupported,
    Io,
}

/// 使用协议层稳定错误码，只返回本地脱敏后的分类。
pub fn failure(error: ornova::Error) -> Failure {
    match error.code() {
        "invalid_input" => Failure::InvalidInput,
        "identity_changed" | "authentication_failed" => Failure::IdentityChanged,
        "invitation_expired" => Failure::InvitationExpired,
        "timeout" | "handshake_timeout" | "punch_timeout" | "stun_timeout"
        | "discovery_deadline" => Failure::Timeout,
        "unsupported"
        | "unsupported_version"
        | "unsupported_suite"
        | "unsupported_encrypted_key"
        | "missing_required_feature"
        | "unsupported_stun_auth"
        | "unsupported_stun_redirect" => Failure::Unsupported,
        "closed" | "unavailable" | "session_expired" => Failure::Unavailable,
        _ => Failure::Io,
    }
}

pub fn copy_identity(identity: &Identity) -> Result<Identity, Failure> {
    let pem = Zeroizing::new(identity.to_pkcs8_pem().map_err(failure)?);
    Identity::from_pkcs8_pem(&pem).map_err(failure)
}

#[derive(Deserialize)]
struct InviteMetadata {
    expires_at: u64,
}

pub fn expires_at(invite: &str) -> Result<u64, Failure> {
    let encoded = invite
        .strip_prefix("ornova://invite/v0#")
        .ok_or(Failure::InvalidInput)?;
    if invite.len() > 4096 {
        return Err(Failure::InvalidInput);
    }
    let bytes = Zeroizing::new(
        URL_SAFE_NO_PAD
            .decode(encoded)
            .map_err(|_| Failure::InvalidInput)?,
    );
    let meta: InviteMetadata = serde_json::from_slice(&bytes).map_err(|_| Failure::InvalidInput)?;
    Ok(meta.expires_at)
}

pub fn unix_seconds() -> Result<u64, Failure> {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|v| v.as_secs())
        .map_err(|_| Failure::Io)
}

pub struct MiniBackend {
    listener: DirectListener,
    pub invite: String,
    pub address: SocketAddr,
    pub expires_at: u64,
}

impl MiniBackend {
    pub fn bind(
        identity: Identity,
        bind_addr: SocketAddr,
        advertise_ip: Option<IpAddr>,
    ) -> Result<Self, Failure> {
        let listener = DirectListener::bind(identity, bind_addr, advertise_ip).map_err(failure)?;
        let invite = listener.invite().map_err(failure)?;
        let expires_at = expires_at(&invite)?;
        let mut address = listener.local_addr().map_err(failure)?;
        if let Some(ip) = advertise_ip {
            address.set_ip(ip);
        }
        Ok(Self {
            listener,
            invite,
            address,
            expires_at,
        })
    }

    pub fn accept(&mut self, timeout: Duration) -> Result<DirectSession, Failure> {
        if unix_seconds()? >= self.expires_at {
            return Err(Failure::InvitationExpired);
        }
        self.listener.accept(timeout).map_err(failure)
    }
}

impl Drop for MiniBackend {
    fn drop(&mut self) {
        use zeroize::Zeroize;
        self.invite.zeroize();
    }
}
