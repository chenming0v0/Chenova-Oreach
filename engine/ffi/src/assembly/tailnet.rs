// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, MediaRouteBinding, PlatformMediaRole};
use crate::{Engine, EngineError};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_core::tailnet_media::TailnetMediaOwner;
use oreach_media_api::{MediaErrorCode as Code, MediaRole, SessionLease};
use serde_json::{json, Value};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};

/// 只保留本Engine的匹配材料；真正授权仍来自一次领取的活owner。
pub(crate) struct TailnetApproval {
    expected: MediaRouteBinding,
    identity: Value,
    owner: Mutex<Option<Arc<TailnetMediaOwner>>>,
    cancelled: AtomicBool,
}
impl TailnetApproval {
    pub fn read(
        engine: &Engine,
        expected: &MediaRouteBinding,
    ) -> Result<Option<Arc<Self>>, EngineError> {
        let Some(view) = view(engine, &expected.session_id)? else {
            return Ok(None);
        };
        matches(expected, &view)?;
        Ok(Some(Arc::new(Self {
            expected: expected.clone(),
            identity: identity(&view)?,
            owner: Mutex::new(None),
            cancelled: AtomicBool::new(false),
        })))
    }
    pub fn validate(&self, engine: &Engine) -> Result<(), EngineError> {
        self.check()?;
        let view = view(engine, &self.expected.session_id)?
            .ok_or_else(|| error(Code::Unauthorized, "Tailnet批准已不存在"))?;
        self.matches(&view)?;
        self.check()
    }
    fn matches(&self, view: &Value) -> Result<(), EngineError> {
        matches(&self.expected, view)?;
        if identity(view)? != self.identity {
            return Err(error(Code::Unauthorized, "Tailnet登录身份或地址已变化"));
        }
        Ok(())
    }
    pub fn claim(&self, engine: &Engine) -> Result<(), EngineError> {
        if self.owner.lock().unwrap().is_some() {
            return Err(error(Code::InvalidState, "Tailnet owner已经领取"));
        }
        // 领取后立即保存；后续校验/代理失败仍由原Job统一撤销与回收。
        let owner = Arc::new(engine.take_tailnet_media(&self.expected.route_id)?);
        *self.owner.lock().unwrap() = Some(owner.clone());
        if self.cancelled.load(Ordering::Acquire) {
            owner.cancel();
        }
        Ok(())
    }
    pub fn owner(&self) -> Result<Arc<TailnetMediaOwner>, EngineError> {
        self.owner
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| error(Code::Unauthorized, "Tailnet owner尚未领取"))
    }
    pub fn check(&self) -> Result<(), EngineError> {
        if self.cancelled.load(Ordering::Acquire) {
            return Err(error(Code::Cancelled, "Tailnet批准已取消"));
        }
        let owner = self.owner.lock().unwrap().clone();
        if let Some(owner) = owner {
            owner.validate()?;
            let role = match self.expected.role {
                PlatformMediaRole::Client => MediaRole::Client,
                PlatformMediaRole::Host => MediaRole::Host,
            };
            if owner.route_id() != self.expected.route_id || owner.role() != role {
                return Err(error(Code::Unauthorized, "Tailnet owner角色或线路不匹配"));
            }
            self.matches(&owner.snapshot())?;
            self.check_lease(&owner.lease())?;
        }
        Ok(())
    }
    pub fn check_lease(&self, lease: &Arc<SessionLease>) -> Result<(), EngineError> {
        lease.validate()?;
        let d = lease.descriptor();
        if !Arc::ptr_eq(lease, &self.owner()?.lease())
            || d.id != self.expected.session_id
            || d.peer_device_id != self.expected.peer_device_id
            || d.generation.0.get() != self.expected.generation
        {
            return Err(error(Code::Unauthorized, "Tailnet lease与批准不匹配"));
        }
        Ok(())
    }
    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
        let owner = self.owner.lock().unwrap().clone();
        if let Some(owner) = owner {
            owner.cancel();
        }
    }
    pub fn namespace(&self) -> String {
        namespace(&self.identity)
    }
}
fn view(engine: &Engine, session: &str) -> Result<Option<Value>, EngineError> {
    let payload = json!({"op":"get", "session_id":session}).to_string();
    match engine.inner.request("tailnet_media", &payload) {
        Ok(raw) => serde_json::from_str(&raw)
            .map(Some)
            .map_err(|_| error(Code::Internal, "Tailnet内部状态无效")),
        Err(e) if e.code == "not_found" => Ok(None),
        Err(e) => Err(e.into()),
    }
}
fn matches(expected: &MediaRouteBinding, view: &Value) -> Result<(), EngineError> {
    let role = match expected.role {
        PlatformMediaRole::Client => "client",
        PlatformMediaRole::Host => "host",
    };
    for (key, value) in [
        ("route_id", expected.route_id.as_str()),
        ("session_id", expected.session_id.as_str()),
        ("peer_id", expected.peer_device_id.as_str()),
        ("peer_device_id", expected.peer_device_id.as_str()),
        ("role", role),
        ("source", "tailscale"),
        ("protocol", "oreach-tailnet-media/1"),
        ("transport", "tailscale"),
        ("grant", "media_session"),
        ("status", "media_authorized"),
        ("state", "active"),
    ] {
        if value.is_empty() || view[key].as_str() != Some(value) {
            return Err(error(Code::Unauthorized, "Tailnet媒体批准上下文不匹配"));
        }
    }
    if expected.grant != "media_session"
        || expected.generation == 0
        || view["generation"].as_u64() != Some(expected.generation)
        || view["media_ready"].as_bool() != Some(false)
        || !expected.profile_id.is_empty()
        || !expected.peer_public_key.is_empty()
    {
        return Err(error(
            Code::Unauthorized,
            "Tailnet用途、世代或身份类型不匹配",
        ));
    }
    Ok(())
}
fn identity(view: &Value) -> Result<Value, EngineError> {
    for key in ["current_node", "local_ip", "peer_ip", "peer_id"] {
        if view[key].as_str().is_none_or(str::is_empty) {
            return Err(error(Code::Unauthorized, "Tailnet身份材料不完整"));
        }
    }
    let generation = view["local_generation"]
        .as_u64()
        .ok_or_else(|| error(Code::Unauthorized, "Tailnet登录代次无效"))?;
    Ok(json!([
        view["current_node"],
        generation,
        view["local_ip"],
        view["peer_ip"],
        view["peer_id"]
    ]))
}
fn namespace(identity: &Value) -> String {
    format!(
        "tailnet/{}",
        URL_SAFE_NO_PAD.encode(
            json!([identity[0], identity[1], identity[4]])
                .to_string()
                .as_bytes()
        )
    )
}

#[cfg(test)]
#[path = "tailnet_tests.rs"]
mod tests;
