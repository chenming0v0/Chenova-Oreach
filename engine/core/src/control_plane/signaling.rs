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
        if value["session_id"] != id {
            return Err(Error::new("identity_changed", "会话快照ID不匹配"));
        }
        polling::store_session(self, value.clone())?;
        Ok(value)
    }
    pub fn create(
        &self,
        target: &str,
        grant: super::SessionGrant,
        key: String,
        cancel: &std::sync::atomic::AtomicBool,
    ) -> Result<Value> {
        super::hex_bytes::<32>(target)?;
        let value=self.mutation("POST","/v0/sessions",json!({"target_device_id":target,"wire_version":ornova::PROTOCOL,"requested_grant":grant}),Some(key),cancel)?;
        grant.check(&value)?;
        polling::store_session(self, value.clone())?;
        self.state.lock().map_err(|_| Error::io())?.polling_until = now()? + 120;
        Ok(value)
    }
    #[allow(clippy::too_many_arguments)]
    pub fn decide(
        &self,
        id: &str,
        revision: u64,
        accept: bool,
        key: String,
        expected_key: Option<&str>,
        grant: super::SessionGrant,
    ) -> Result<Value> {
        let _decision = self.decision_io.lock().map_err(|_| Error::io())?;
        super::hex_bytes::<16>(&key)?;
        let old = self.session(id)?;
        let consent = expected_key.unwrap_or("").to_owned();
        let request = (key.clone(), revision, accept, consent, grant);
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
            grant.check(&old)?;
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
        let body = if accept {
            json!({"expected_revision":revision,"expected_grant":grant})
        } else {
            json!({"expected_revision":revision})
        };
        let value = self.mutation(
            "POST",
            &format!("/v0/sessions/{id}/{action}"),
            body,
            Some(key),
            &self.cancel,
        )?;
        polling::store_session(self, value.clone())?;
        if accept {
            grant.check(&value)?;
            if value["session_id"] != id
                || value["state"] != "accepted"
                || value["initiator"] != old["initiator"]
                || value["target"] != old["target"]
                || number(&value, "revision")? <= revision
                || number(&value, "expires_at")? <= now()?
            {
                return Err(Error::new(
                    "authorization_denied",
                    "批准响应与本机确认不匹配",
                ));
            }
            self.state.lock().map_err(|_| Error::io())?.polling_until =
                number(&value, "expires_at")?;
            self.approved
                .lock()
                .map_err(|_| Error::io())?
                .entry(id.to_owned())
                .or_insert(super::grant::LocalApproval {
                    session_id: id.to_owned(),
                    pending_revision: revision,
                    accepted_revision: number(&value, "revision")?,
                    peer_key: super::decode(text(
                        &old["initiator"]["identity_key"],
                        "public_key",
                    )?)?,
                    grant,
                    consumed: false,
                });
        }
        Ok(super::public_session(value))
    }
    pub fn authorize_same_account_host(
        &self,
        id: &str,
        revision: u64,
        peer_key: &str,
    ) -> Result<Value> {
        let grant = super::SessionGrant::MediaSession;
        self.check()?;
        if !self.same_account_host {
            return Err(Error::new(
                "permission_denied",
                "此设备的同账号远控尚未就绪",
            ));
        }
        let value = self.session(id)?;
        grant.check(&value)?;
        if value["target"]["device_id"] != self.device["device_id"]
            || value["target"]["identity_key"]["public_key"]
                != self.device["identity_key"]["public_key"]
            || value["initiator"]["identity_key"]["public_key"] != peer_key
            || number(&value, "revision")? < revision
            || number(&value, "expires_at")? <= now()?
        {
            return Err(Error::new("identity_changed", "远控会话身份或期限已变化"));
        }
        let peer_id = text(&value["initiator"], "device_id")?;
        super::hex_bytes::<32>(peer_id)?;
        if peer_id == text(&self.device, "device_id")? {
            return Err(Error::new("permission_denied", "不能远控本机"));
        }
        let peer_bytes = super::decode::<32>(peer_key)?;
        if ornova::identity::hex(&ornova::identity::device_id(&peer_bytes)) != peer_id {
            return Err(Error::new("identity_changed", "发起设备 ID 与公钥不符"));
        }
        if let Some(challenge) = value.get("assist_challenge_id") {
            let mut invitation = self.assist_invitation.lock().map_err(|_| Error::io())?;
            let time = now()?;
            if value["state"] != "accepted"
                || !invitation.as_ref().is_some_and(|(id, expiry)| {
                    challenge.as_str() == Some(id.as_str()) && *expiry > time
                })
            {
                return Err(Error::new("permission_denied", "设备没有发起这次协助邀请"));
            }
            invitation.take();
        } else {
            // 此接口按账号授权，设备 ID 和公钥都必须与当前账号可见的设备记录匹配。
            let peer = self.source.request(
                "GET",
                &format!("/v0/devices/{peer_id}"),
                Some(&self.account_token()),
                None,
                None,
                &self.cancel,
                None,
            )?;
            if peer["device_id"] != peer_id || peer["identity_key"]["public_key"] != peer_key {
                return Err(Error::new(
                    "identity_changed",
                    "发起设备的账号归属或公钥已变化",
                ));
            }
        }
        if value["state"] == "pending" {
            return self.decide(
                id,
                revision,
                true,
                super::random_id()?,
                Some(peer_key),
                grant,
            );
        }
        if value["state"] != "accepted" || revision == 0 {
            return Err(Error::new("state_conflict", "远控会话已结束"));
        }
        self.approved
            .lock()
            .map_err(|_| Error::io())?
            .entry(id.into())
            .or_insert(super::grant::LocalApproval {
                session_id: id.into(),
                pending_revision: 0,
                accepted_revision: revision,
                peer_key: peer_bytes,
                grant,
                consumed: false,
            });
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
