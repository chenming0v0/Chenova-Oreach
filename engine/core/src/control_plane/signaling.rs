// SPDX-License-Identifier: AGPL-3.0-only
use super::{now, number, polling, text, Profile};
use crate::{Error, Result};
use serde_json::{json, Value};
impl Profile {
    pub fn listen_window(&self, seconds: u64) -> Result<Value> {
        if !(1..=120).contains(&seconds) {
            return Err(Error::invalid("监听窗口须为1至120秒"));
        }
        let current = self
            .desired_listen
            .load(std::sync::atomic::Ordering::Acquire);
        if current <= now()? {
            self.desired_listen
                .store(now()? + seconds, std::sync::atomic::Ordering::Release);
        }
        polling::renew(self)
    }
    pub fn stop_listening(&self) -> Result<Value> {
        {
            let mut s = self.state.lock().map_err(|_| Error::io())?;
            s.listening_until = 0;
        }
        self.desired_listen
            .store(0, std::sync::atomic::Ordering::Release);
        polling::renew(self)
    }
    pub fn session(&self, id: &str) -> Result<Value> {
        super::hex_bytes::<16>(id)?;
        let value = self.api("GET", &format!("/v0/sessions/{id}"), None, None)?;
        polling::store_session(self, value.clone())?;
        Ok(value)
    }
    pub fn create(
        &self,
        target: &str,
        key: String,
        cancel: &std::sync::atomic::AtomicBool,
    ) -> Result<Value> {
        super::hex_bytes::<32>(target)?;
        let value=self.mutation("POST","/v0/sessions",json!({"target_device_id":target,"wire_version":ornova::PROTOCOL,"requested_grant":"diagnostic_echo"}),Some(key),cancel)?;
        polling::store_session(self, value.clone())?;
        self.state.lock().map_err(|_| Error::io())?.polling_until = now()? + 120;
        Ok(value)
    }
    pub fn decide(
        &self,
        id: &str,
        revision: u64,
        accept: bool,
        key: String,
        expected_key: Option<&str>,
    ) -> Result<Value> {
        super::hex_bytes::<16>(&key)?;
        let old = self.session(id)?;
        let consent = expected_key.unwrap_or("").to_owned();
        let request = (key.clone(), revision, accept, consent);
        let replay = self.decisions.lock().map_err(|_| Error::io())?.get(id) == Some(&request);
        if old["target"]["device_id"] != self.device["device_id"] {
            return Err(Error::new(
                "permission_denied",
                "只有目标设备可以批准或拒绝",
            ));
        }
        if !replay && (number(&old, "revision")? != revision || old["state"] != "pending") {
            return Err(Error::new("state_conflict", "会话状态已变化，请重新确认"));
        }
        if accept {
            if !replay && self.state.lock().map_err(|_| Error::io())?.listening_until <= now()? {
                return Err(Error::new("permission_denied", "本地监听授权窗口已关闭"));
            }
            let key =
                expected_key.ok_or_else(|| Error::invalid("批准须携带用户确认的发起者公钥"))?;
            if old["initiator"]["identity_key"]["public_key"] != key {
                return Err(Error::new("identity_changed", "发起者身份与确认内容不同"));
            }
        }
        {
            let mut decisions = self.decisions.lock().map_err(|_| Error::io())?;
            if decisions.len() >= 400 && !decisions.contains_key(id) {
                return Err(Error::new("unavailable", "本地审批记录已满"));
            }
            decisions.insert(id.into(), request);
        }
        let action = if accept { "accept" } else { "reject" };
        let value = self.mutation(
            "POST",
            &format!("/v0/sessions/{id}/{action}"),
            json!({"expected_revision":revision}),
            Some(key),
            &self.cancel,
        )?;
        polling::store_session(self, value.clone())?;
        if accept {
            self.state.lock().map_err(|_| Error::io())?.polling_until =
                number(&value, "expires_at")?;
            self.approved.lock().map_err(|_| Error::io())?.insert(
                id.to_owned(),
                text(&old["initiator"]["identity_key"], "public_key")?.to_owned(),
            );
        }
        Ok(super::public_session(value))
    }
    pub fn close_session(&self, id: &str, reason: &str) -> Result<Value> {
        super::hex_bytes::<16>(id)?;
        if !["user_cancelled", "connect_failed", "coordination_complete"].contains(&reason) {
            return Err(Error::invalid("关闭原因无效"));
        }
        if self
            .active_session
            .lock()
            .map_err(|_| Error::io())?
            .as_deref()
            == Some(id)
        {
            self.cancel_transport();
        }
        self.approved.lock().map_err(|_| Error::io())?.remove(id);
        let value = self.mutation(
            "POST",
            &format!("/v0/sessions/{id}/close"),
            json!({"reason":reason}),
            Some(super::random_id()?),
            &self.cancel,
        )?;
        polling::store_session(self, value.clone())?;
        Ok(super::public_session(value))
    }
}
