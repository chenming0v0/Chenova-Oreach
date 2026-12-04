// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, PlatformMediaRole};
use crate::{Engine, EngineError};
use oreach_media_api::MediaErrorCode as Code;

/// 壳只提供待匹配标识；授权始终由同Engine的可信引用和租约决定。
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct MediaRouteBinding {
    pub profile_id: String,
    pub route_id: String,
    pub session_id: String,
    pub peer_device_id: String,
    pub peer_public_key: String,
    pub role: PlatformMediaRole,
    pub generation: u64,
    pub grant: String,
}
#[cfg(any(windows, test))]
impl MediaRouteBinding {
    pub(super) fn matches_status(&self, status: &serde_json::Value) -> Result<(), EngineError> {
        let role = match self.role {
            PlatformMediaRole::Client => "client",
            PlatformMediaRole::Host => "host",
        };
        for (key, expected) in [
            ("profile_id", self.profile_id.as_str()),
            ("route_id", self.route_id.as_str()),
            ("session_id", self.session_id.as_str()),
            ("control_session_id", self.session_id.as_str()),
            ("peer_device_id", self.peer_device_id.as_str()),
            ("peer_public_key", self.peer_public_key.as_str()),
            ("role", role),
            ("grant", "media_session"),
            ("status", "media_authorized"),
            ("protocol", "ornova/0.2"),
            ("transport", "quic-v1"),
        ] {
            if expected.is_empty() || status[key].as_str() != Some(expected) {
                return Err(error(Code::Unauthorized, "控制面媒体上下文不匹配"));
            }
        }
        if self.grant != "media_session"
            || self.generation == 0
            || status["generation"].as_u64() != Some(self.generation)
            || status["media_ready"].as_bool() != Some(false)
            || !matches!(status["source"].as_str(), Some("official" | "self_hosted"))
        {
            return Err(error(Code::Unauthorized, "控制面媒体用途或世代不匹配"));
        }
        Ok(())
    }
}

#[uniffi::export]
impl Engine {
    /// 快速登记接管任务；网络、offer与唯一reader等待在独立线程执行。
    pub fn media_route_takeover(
        self: std::sync::Arc<Self>,
        binding: MediaRouteBinding,
    ) -> Result<u64, EngineError> {
        #[cfg(windows)]
        {
            let trusted = windows::ControlBinding::read(&self, binding)?;
            let role = trusted.expected.role;
            let checking = trusted.clone();
            self.windows_assembly()?
                .begin_bound_transport(role, Some(trusted), move |job| {
                    job.check()?;
                    checking.validate(&self)?;
                    if let Some(tailnet) = &checking.tailnet {
                        tailnet.claim(&self)?;
                        let lease = tailnet.owner()?.lease();
                        job.bind_lease(&lease);
                        job.check()?;
                        return Ok(None);
                    }
                    let transport = self.take_media_transport(&checking.expected.route_id)?;
                    // 先发布取消句柄及session，后续任何校验失败仍可撤销、join。
                    job.bind_transport(&transport);
                    checking.validate_transport(&self, &transport)?;
                    Ok(Some(transport))
                })
        }
        #[cfg(not(windows))]
        {
            let _ = binding;
            Err(error(Code::Unsupported, "当前平台尚未接入控制面媒体装配"))
        }
    }
}

#[cfg(windows)]
pub(super) mod windows {
    use super::*;
    use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
    use oreach_core::{control_plane::AuthenticatedSessionRef, media::RouteTransport};
    use std::sync::{Arc, Mutex};

    #[derive(Clone)]
    pub(crate) struct ControlBinding {
        pub expected: MediaRouteBinding,
        reference: Option<AuthenticatedSessionRef>,
        pub tailnet: Option<Arc<super::super::tailnet::TailnetApproval>>,
    }
    impl ControlBinding {
        pub fn read(engine: &Engine, expected: MediaRouteBinding) -> Result<Self, EngineError> {
            let tailnet = super::super::tailnet::TailnetApproval::read(engine, &expected)?;
            let reference = if tailnet.is_some() {
                None
            } else {
                Some(engine.authenticated_session()?)
            };
            let value = Self {
                expected,
                reference,
                tailnet,
            };
            value.validate(engine)?;
            Ok(value)
        }
        pub fn validate(&self, engine: &Engine) -> Result<(), EngineError> {
            if let Some(tailnet) = &self.tailnet {
                return tailnet.validate(engine);
            }
            let reference = self.reference.as_ref().unwrap();
            reference.validate()?;
            let current = engine.authenticated_session()?;
            let e = &self.expected;
            for reference in [reference, &current] {
                reference.validate()?;
                if reference.grant() != "media_session"
                    || reference.route_id() != e.route_id
                    || reference.session_id() != e.session_id
                    || reference.peer_device_id() != e.peer_device_id
                    || URL_SAFE_NO_PAD.encode(reference.peer_public_key()) != e.peer_public_key
                {
                    return Err(error(Code::Unauthorized, "可信媒体引用已变化"));
                }
            }
            // profile/role在core中生成，与上面仍有效的route/session共同绑定；不读取壳的授权JSON。
            let status = engine.inner.request("status", "{}")?;
            let status = serde_json::from_str(&status)
                .map_err(|_| error(Code::Internal, "可信会话状态无效"))?;
            e.matches_status(&status)?;
            reference.validate()?;
            Ok(())
        }
        pub fn validate_transport(
            &self,
            engine: &Engine,
            route: &RouteTransport,
        ) -> Result<(), EngineError> {
            self.validate(engine)?;
            route.lease.validate()?;
            let descriptor = route.lease.descriptor();
            if descriptor.id != self.expected.session_id
                || descriptor.peer_device_id != self.expected.peer_device_id
                || descriptor.generation.0.get() != self.expected.generation
            {
                return Err(error(Code::Unauthorized, "唯一媒体读者与批准不匹配"));
            }
            Ok(())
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
        pub fn cancel(&self) {
            if let Some(tailnet) = &self.tailnet {
                tailnet.cancel();
            }
        }
    }

    /// 同一client在完全回收后才切换命名空间，覆盖配对读写的整个生命周期。
    pub(crate) struct ScopedSecrets {
        inner: Box<dyn super::super::PlatformMediaSecrets>,
        profile: Mutex<Option<String>>,
    }
    impl ScopedSecrets {
        pub fn new(inner: Box<dyn super::super::PlatformMediaSecrets>) -> Arc<Self> {
            Arc::new(Self {
                inner,
                profile: Mutex::new(None),
            })
        }
        pub fn bind(&self, profile: Option<&str>) {
            *self.profile.lock().unwrap() = profile.map(|p| URL_SAFE_NO_PAD.encode(p.as_bytes()));
        }
        pub fn bind_tailnet(&self, namespace: String) {
            *self.profile.lock().unwrap() = Some(namespace);
        }
        fn key(&self, key: String) -> String {
            match self.profile.lock().unwrap().as_ref() {
                Some(profile) if profile.starts_with("tailnet/") => format!("{profile}/{key}"),
                Some(profile) => format!("profile/{profile}/{key}"),
                None => key,
            }
        }
    }
    impl super::super::PlatformMediaSecrets for Arc<ScopedSecrets> {
        fn read(&self, key: String) -> Result<Option<Vec<u8>>, EngineError> {
            self.inner.read(self.key(key))
        }
        fn write(&self, key: String, value: Vec<u8>) -> Result<(), EngineError> {
            self.inner.write(self.key(key), value)
        }
        fn remove(&self, key: String) -> Result<(), EngineError> {
            self.inner.remove(self.key(key))
        }
    }
}

#[cfg(test)]
#[path = "control_plane_tests.rs"]
mod tests;
