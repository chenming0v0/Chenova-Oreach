// SPDX-License-Identifier: AGPL-3.0-only
mod candidates;
mod established;
mod grant;
pub use grant::SessionGrant;
mod lease_state;
#[cfg(test)]
mod lease_tests;
mod material;
#[cfg(test)]
mod material_tests;
pub(crate) mod polling;
pub(crate) mod profile;
mod reference;
mod registration;
mod relay;
mod renewal;
mod signaling;
pub(crate) mod sponsored;
pub(crate) mod tailcat;
pub(crate) mod transport;
use crate::{Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
pub(crate) use profile::{Profile, Source};
pub use reference::AuthenticatedSessionRef;
use serde_json::Value;
use std::{
    collections::{HashMap, HashSet},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
};

#[derive(Default)]
pub(crate) struct ControlPlane {
    profiles: Mutex<HashMap<String, Arc<Profile>>>,
    registrations: Mutex<HashMap<String, Arc<AtomicBool>>>,
    closed: AtomicBool,
    retiring: Mutex<HashMap<String, Arc<AtomicBool>>>,
    official: Mutex<HashSet<String>>,
}
impl ControlPlane {
    pub fn backend(&self, input: crate::backend::Input) -> Result<Value> {
        self.cancel_backend_scope(&input)?;
        let method = input.method.clone();
        let path = input.path.clone();
        let request_token = input.token.clone().map(zeroize::Zeroizing::new);
        let is_qr_poll = method == "POST"
            && path.starts_with("/v0/auth/qr_login/")
            && path.ends_with("/poll");
        let sync_token = (method == "POST"
            && (path == "/v0/auth/refresh" || path == "/v0/auth/login" || is_qr_poll))
            || (method == "GET" && path == "/v0/account");
        let profiles = if sync_token {
            let origin = crate::backend::target(&input.url, &input.path)?
                .origin()
                .ascii_serialization();
            self.all()
                .into_iter()
                .filter(|p| {
                    p.source.url == origin
                        && p.source.fingerprint == input.fingerprint
                        && p.source.certificate_pem == input.certificate_pem
                })
                .collect()
        } else {
            Vec::new()
        };
        let result = crate::backend::request(input)?;
        if !profiles.is_empty() {
            let synced: Option<(&str, &str)> = if method == "GET" && path == "/v0/account" {
                result["account_id"].as_str().zip(
                    request_token
                        .as_deref()
                        .map(String::as_str)
                        .filter(|s| s.starts_with("a1_") && s.len() == 46),
                )
            } else {
                let session = if is_qr_poll {
                    if result["state"] == "complete" {
                        &result["login"]
                    } else {
                        &Value::Null
                    }
                } else {
                    &result
                };
                if session["token_type"] == "Bearer" {
                    session["account"]["account_id"].as_str().zip(
                        session["access_token"]
                            .as_str()
                            .filter(|s| s.starts_with("a1_") && s.len() == 46),
                    )
                } else {
                    None
                }
            };
            if let Some((account_id, token)) = synced {
                // 只接受同一可信服务返回、且属于当前登记账号的新访问令牌（官方与自建均同步）。
                for p in profiles {
                    if p.account["account_id"] == account_id {
                        p.update_account_token(token);
                    }
                }
            }
        }
        Ok(result)
    }
    pub fn cancel_backend_scope(&self, input: &crate::backend::Input) -> Result<()> {
        let origin = crate::backend::target(&input.url, &input.path)?
            .origin()
            .ascii_serialization();
        for p in self.all() {
            if p.source.url != origin || input.token.as_deref() != Some(p.account_token().as_str())
            {
                continue;
            }
            let logout = input.method == "POST" && input.path == "/v0/auth/logout";
            let revoke = input.method == "DELETE"
                && input.path
                    == format!(
                        "/v0/devices/{}",
                        p.device["device_id"].as_str().unwrap_or_default()
                    );
            if logout || revoke {
                p.stop();
            }
        }
        Ok(())
    }
    pub fn configure_official(&self, origin: &str) -> Result<()> {
        let origin = crate::backend::target(origin, "/v0")?
            .origin()
            .ascii_serialization();
        self.official
            .lock()
            .map_err(|_| Error::io())?
            .insert(origin);
        Ok(())
    }
    pub fn get(&self, id: &str) -> Result<Arc<Profile>> {
        let p = self
            .profiles
            .lock()
            .map_err(|_| Error::io())?
            .get(id)
            .cloned()
            .ok_or_else(|| Error::new("unauthorized", "此配置尚未登记设备"))?;
        p.check()?;
        Ok(p)
    }
    pub fn all(&self) -> Vec<Arc<Profile>> {
        self.profiles
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .values()
            .cloned()
            .collect()
    }
    pub fn register(
        &self,
        identity: &ornova::Identity,
        mut input: profile::Registration,
    ) -> Result<Value> {
        input.source.url = crate::backend::target(&input.source.url, "/v0")?
            .origin()
            .ascii_serialization();
        let id = input.source.profile_id.clone();
        let origin = input.source.url.clone();
        if id.is_empty() || id.len() > 128 {
            return Err(Error::invalid("profile_id 长度无效"));
        }
        let cancel = Arc::new(AtomicBool::new(false));
        {
            let mut busy = self.registrations.lock().map_err(|_| Error::io())?;
            if self.closed.load(Ordering::Acquire) {
                return Err(Error::unavailable());
            }
            {
                let mut retiring = self.retiring.lock().map_err(|_| Error::io())?;
                retiring.retain(|_, done| !done.load(Ordering::Acquire));
                if retiring.contains_key(&origin) {
                    return Err(Error::new(
                        "invalid_state",
                        "此服务器正在撤销旧凭据，请稍后重新登记",
                    ));
                }
            }
            if self
                .all()
                .iter()
                .any(|p| p.source.profile_id != id && p.source.url == origin)
            {
                return Err(Error::new(
                    "invalid_state",
                    "同一服务器的本机身份只能属于一个活动配置",
                ));
            }
            if !busy.is_empty() {
                return Err(Error::new("invalid_state", "此配置正在登记设备"));
            }
            if busy.len() + self.all().len() >= 16 {
                return Err(Error::new("unavailable", "同时启用的配置过多"));
            }
            busy.insert(id.clone(), cancel.clone());
        }
        if let Some(old) = self.profiles.lock().map_err(|_| Error::io())?.remove(&id) {
            old.stop();
        }
        let official = self
            .official
            .lock()
            .map_err(|_| Error::io())?
            .contains(&origin);
        let result = profile::register(
            identity,
            input,
            cancel.clone(),
            if official { "official" } else { "self_hosted" },
        );
        let mut busy = self.registrations.lock().map_err(|_| Error::io())?;
        busy.remove(&id);
        let p = result?;
        if cancel.load(Ordering::Acquire) || self.closed.load(Ordering::Acquire) {
            p.stop();
            return Err(Error::new("cancelled", "登记已取消"));
        }
        let value = p.public();
        self.profiles
            .lock()
            .map_err(|_| Error::io())?
            .insert(id, p.clone());
        if let Err(e) = polling::spawn(p.clone()) {
            p.stop();
            return Err(e);
        }
        Ok(value)
    }
    pub fn revoke_self(&self, id: &str) -> Result<Value> {
        self.retire(id, false, None)
    }
    pub fn logout(&self, id: &str, refresh: Option<String>) -> Result<Value> {
        self.retire(id, true, refresh.map(zeroize::Zeroizing::new))
    }
    fn retire(
        &self,
        id: &str,
        logout: bool,
        refresh: Option<zeroize::Zeroizing<String>>,
    ) -> Result<Value> {
        let busy = self.registrations.lock().map_err(|_| Error::io())?;
        if let Some(c) = busy.get(id) {
            c.store(true, Ordering::Release);
        }
        let p = self.profiles.lock().map_err(|_| Error::io())?.remove(id);
        let Some(p) = p else {
            return Ok(if logout {
                serde_json::json!({"logged_out":true})
            } else {
                serde_json::json!({"revoked":true})
            });
        };
        p.stop();
        let done = Arc::new(AtomicBool::new(false));
        self.retiring
            .lock()
            .map_err(|_| Error::io())?
            .insert(p.source.url.clone(), done.clone());
        drop(busy);
        let refresh = refresh.filter(|token| token.starts_with("r1_") && token.len() == 46);
        let wait_for_revocation = refresh.is_some();
        let finished = done.clone();
        let revoke = move || {
            let cancel = AtomicBool::new(false);
            let device_result = p.source.request(
                "DELETE",
                &format!(
                    "/v0/devices/{}",
                    p.device["device_id"].as_str().unwrap_or_default()
                ),
                Some(&p.account_token()),
                None,
                None,
                &cancel,
                None,
            );
            let session_result = if let Some(refresh) = refresh {
                p.source.request(
                    "POST",
                    "/v0/auth/revoke",
                    None,
                    Some(serde_json::json!({"refresh_token": refresh.as_str()})),
                    None,
                    &cancel,
                    None,
                )
            } else if logout {
                p.source.request(
                    "POST",
                    "/v0/auth/logout",
                    Some(&p.account_token()),
                    None,
                    None,
                    &cancel,
                    None,
                )
            } else {
                Ok(Value::Null)
            };
            done.store(true, Ordering::Release);
            session_result.and(device_result)
        };
        // 长期会话向客户端返回设备和账号的实际撤销结果。
        if wait_for_revocation {
            revoke()?;
            return Ok(serde_json::json!({"logged_out":true,"remote_revocation":"complete"}));
        }
        std::thread::Builder::new()
            .name("oreach-revoke".into())
            .spawn(move || {
                let _ = revoke();
            })
            .map_err(|_| {
                finished.store(true, Ordering::Release);
                Error::io()
            })?;
        Ok(if logout {
            serde_json::json!({"logged_out":true,"remote_revocation":"pending"})
        } else {
            serde_json::json!({"revoked":true,"remote_revocation":"pending"})
        })
    }
    pub fn shutdown(&self) {
        self.closed.store(true, Ordering::Release);
        for c in self
            .registrations
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .values()
        {
            c.store(true, Ordering::Release);
        }
        let profiles =
            std::mem::take(&mut *self.profiles.lock().unwrap_or_else(|e| e.into_inner()));
        for p in profiles.values() {
            p.stop();
        }
    }
}
pub(crate) fn now() -> Result<u64> {
    oreach_mini_backend::unix_seconds().map_err(Into::into)
}
pub(crate) fn millis() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}
pub(crate) fn text<'a>(v: &'a Value, key: &str) -> Result<&'a str> {
    v[key]
        .as_str()
        .ok_or_else(|| Error::new("invalid_response", "控制面字段类型无效"))
}
pub(crate) fn number(v: &Value, key: &str) -> Result<u64> {
    v[key]
        .as_u64()
        .ok_or_else(|| Error::new("invalid_response", "控制面时间或序号无效"))
}
pub(crate) fn decode<const N: usize>(s: &str) -> Result<[u8; N]> {
    let bytes = URL_SAFE_NO_PAD
        .decode(s)
        .map_err(|_| Error::invalid("base64url 无效"))?;
    if URL_SAFE_NO_PAD.encode(&bytes) != s {
        return Err(Error::invalid("base64url 非规范编码"));
    }
    bytes.try_into().map_err(|_| Error::invalid("字节长度无效"))
}
pub(crate) fn hex_bytes<const N: usize>(s: &str) -> Result<[u8; N]> {
    if s.len() != N * 2
        || !s
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    {
        return Err(Error::invalid("十六进制标识无效"));
    }
    let mut bytes = [0; N];
    for (i, b) in bytes.iter_mut().enumerate() {
        *b =
            u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).map_err(|_| Error::invalid("标识无效"))?;
    }
    if N == 16 && bytes.iter().all(|b| *b == 0) {
        return Err(Error::invalid("对象标识不得全零"));
    }
    Ok(bytes)
}
pub(crate) fn random_id() -> Result<String> {
    use rand_core::RngCore;
    let mut bytes = [0; 16];
    rand_core::OsRng
        .try_fill_bytes(&mut bytes)
        .map_err(|_| Error::io())?;
    Ok(ornova::identity::hex(&bytes))
}
pub(crate) fn public_session(mut v: Value) -> Value {
    if let Some(o) = v.as_object_mut() {
        o.remove("route_offer");
        o.remove("route_permit");
        o.remove("admission");
        o.remove("candidate_sets");
    }
    v
}

pub(crate) fn wipe_json(v: &mut Value) {
    use zeroize::Zeroize;
    match v {
        Value::String(s) => s.zeroize(),
        Value::Array(v) => v.iter_mut().for_each(wipe_json),
        Value::Object(v) => v.values_mut().for_each(wipe_json),
        _ => {}
    }
}
