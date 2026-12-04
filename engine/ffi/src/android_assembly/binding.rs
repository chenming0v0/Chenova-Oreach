// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, AndroidMediaRouteBinding};
use crate::assembly::{tailnet::TailnetApproval, MediaRouteBinding};
use crate::{assembly::PlatformMediaRole, Engine, EngineError};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_core::control_plane::AuthenticatedSessionRef;
use oreach_media_api::{MediaErrorCode as Code, SessionLease};
use std::sync::Arc;

pub(super) struct Binding {
    pub expected: AndroidMediaRouteBinding,
    reference: Option<AuthenticatedSessionRef>,
    pub tailnet: Option<Arc<TailnetApproval>>,
}
impl Binding {
    pub fn read(engine: &Engine, expected: AndroidMediaRouteBinding) -> Result<Self, EngineError> {
        let tailnet = TailnetApproval::read(
            engine,
            &MediaRouteBinding {
                profile_id: expected.profile_id.clone(),
                route_id: expected.route_id.clone(),
                session_id: expected.session_id.clone(),
                peer_device_id: expected.peer_device_id.clone(),
                peer_public_key: expected.peer_public_key.clone(),
                role: expected.role,
                generation: expected.generation,
                grant: expected.grant.clone(),
            },
        )?;
        let reference = if tailnet.is_some() {
            None
        } else {
            Some(engine.authenticated_session()?)
        };
        let bound = Self {
            expected,
            reference,
            tailnet,
        };
        bound.validate(engine)?;
        Ok(bound)
    }
    pub fn check(&self) -> Result<(), EngineError> {
        if let Some(tailnet) = &self.tailnet {
            return tailnet.check();
        }
        self.reference
            .as_ref()
            .unwrap()
            .validate()
            .map_err(Into::into)
    }
    pub fn current(&self, engine: &Engine) -> Result<(), EngineError> {
        if self.tailnet.is_some() {
            // 调用者job.check已复核活owner和同一lease，避免重复原生身份查询。
            return Ok(());
        }
        self.check()?;
        let current = engine.authenticated_session()?;
        for reference in [self.reference.as_ref().unwrap(), &current] {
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
        if let Some(tailnet) = &self.tailnet {
            return tailnet.validate(engine);
        }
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
    pub fn cancel(&self) {
        if let Some(tailnet) = &self.tailnet {
            tailnet.cancel();
        }
    }
    pub fn lease(&self, lease: &Arc<SessionLease>) -> Result<(), EngineError> {
        self.check()?;
        if let Some(tailnet) = &self.tailnet {
            return tailnet.check_lease(lease);
        }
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
