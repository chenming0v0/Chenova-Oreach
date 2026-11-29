// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, AndroidMediaRouteBinding};
use crate::{assembly::PlatformMediaRole, Engine, EngineError};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_core::control_plane::AuthenticatedSessionRef;
use oreach_media_api::{MediaErrorCode as Code, SessionLease};

pub(super) struct Binding {
    pub expected: AndroidMediaRouteBinding,
    reference: AuthenticatedSessionRef,
}
impl Binding {
    pub fn read(engine: &Engine, expected: AndroidMediaRouteBinding) -> Result<Self, EngineError> {
        let bound = Self {
            expected,
            reference: engine.authenticated_session()?,
        };
        bound.validate(engine)?;
        Ok(bound)
    }
    pub fn check(&self) -> Result<(), EngineError> {
        self.reference.validate().map_err(Into::into)
    }
    pub fn current(&self, engine: &Engine) -> Result<(), EngineError> {
        self.check()?;
        let current = engine.authenticated_session()?;
        for reference in [&self.reference, &current] {
            reference.validate()?;
            let e = &self.expected;
            if reference.grant() != "media_session"
                || e.grant != "media_session"
                || reference.route_id() != e.route_id
                || reference.session_id() != e.session_id
                || reference.peer_device_id() != e.peer_device_id
                || URL_SAFE_NO_PAD.encode(reference.peer_public_key()) != e.peer_public_key
            {
                return Err(error(Code::Unauthorized, "Android可信媒体引用已变化"));
            }
        }
        Ok(())
    }
    pub fn validate(&self, engine: &Engine) -> Result<(), EngineError> {
        self.current(engine)?;
        // core未公开profile/role getter，使用本Engine生成的状态补齐字段，再复核活引用。
        let status: serde_json::Value =
            serde_json::from_str(&engine.inner.request("status", "{}")?)
                .map_err(|_| error(Code::Internal, "当前Engine会话状态无效"))?;
        let e = &self.expected;
        for (field, expected) in [
            ("profile_id", e.profile_id.as_str()),
            ("route_id", e.route_id.as_str()),
            ("session_id", e.session_id.as_str()),
            ("control_session_id", e.session_id.as_str()),
            ("peer_device_id", e.peer_device_id.as_str()),
            ("peer_public_key", e.peer_public_key.as_str()),
            ("grant", "media_session"),
            ("status", "media_authorized"),
            ("protocol", "ornova/0.2"),
            ("transport", "quic-v1"),
            (
                "role",
                match e.role {
                    PlatformMediaRole::Host => "host",
                    PlatformMediaRole::Client => "client",
                },
            ),
        ] {
            if expected.is_empty() || status[field].as_str() != Some(expected) {
                return Err(error(Code::Unauthorized, "Android媒体批准上下文不匹配"));
            }
        }
        if e.generation == 0
            || status["generation"].as_u64() != Some(e.generation)
            || status["media_ready"].as_bool() != Some(false)
            || !matches!(status["source"].as_str(), Some("official" | "self_hosted"))
        {
            return Err(error(
                Code::Unauthorized,
                "Android媒体角色、来源或世代不匹配",
            ));
        }
        self.current(engine)
    }
    pub fn lease(&self, lease: &SessionLease) -> Result<(), EngineError> {
        self.check()?;
        lease.validate()?;
        let d = lease.descriptor();
        if d.id != self.expected.session_id
            || d.peer_device_id != self.expected.peer_device_id
            || d.generation.0.get() != self.expected.generation
        {
            return Err(error(Code::Unauthorized, "媒体lease与批准不匹配"));
        }
        Ok(())
    }
}
