// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control_plane::{self, transport::Selection, SessionGrant},
    Engine, Error, Result,
};
use serde_json::{json, Value};

// 与应用展示凭据的条件保持一致，避免用户看到签发失败时本机仍授权接入。
pub(super) fn checked_invitation(value: &Value, now: u64) -> Result<(String, u64)> {
    let id = value["assist_id"]
        .as_str()
        .ok_or_else(|| Error::new("assistance_unavailable", "服务器未提供协助 ID"))?;
    let code = control_plane::text(value, "verification_code")?;
    let challenge = control_plane::text(value, "challenge_id")?;
    if id.len() != 9
        || !id.bytes().all(|b| b.is_ascii_digit())
        || code.len() != 10
        || !code
            .bytes()
            .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit())
        || control_plane::hex_bytes::<16>(challenge).is_err()
    {
        return Err(Error::new("invalid_response", "协助凭据格式无效"));
    }
    let expires_at = control_plane::number(value, "expires_at")?;
    if expires_at <= now {
        return Err(Error::new("device_offline", "本机协助监听窗口已结束"));
    }
    if expires_at > now.saturating_add(120) {
        return Err(Error::new("invalid_response", "协助授权期限超过 120 秒"));
    }
    Ok((challenge.to_owned(), expires_at))
}

impl Engine {
    pub(super) fn start_assistance(
        &self,
        profile: std::sync::Arc<control_plane::Profile>,
        username: &str,
        code: &str,
        route: Option<&str>,
        idempotency: Option<String>,
    ) -> Result<Value> {
        let epoch = self
            .connection_epoch
            .load(std::sync::atomic::Ordering::Acquire);
        if !self.media_ready(false) {
            return Err(Error::new("unsupported", "本机媒体控制端尚未就绪"));
        }
        profile.check()?;
        let current = profile.source.request(
            "GET",
            "/v0/account",
            Some(&profile.account_token()),
            None,
            None,
            &profile.cancel,
            None,
        )?;
        if current["account_id"] != profile.account["account_id"] {
            return Err(Error::new("unauthorized", "登录身份已变化"));
        }
        let grant = SessionGrant::MediaSession;
        let mut body = json!({"target_username":username,"target_device_code":code,"wire_version":ornova::PROTOCOL,"requested_grant":grant});
        if username.len() == 9 && username.bytes().all(|b| b.is_ascii_digit()) {
            body.as_object_mut().unwrap().remove("target_username");
            body["target_assist_id"] = json!(username);
        }
        let mut provider = None;
        let mut tunnel = None;
        match route {
            Some("tailscale") => {
                let (link, key) = self
                    .tunnel
                    .assist_engine()?
                    .assist_key()
                    .map_err(|e| Error::new(&e.code, &e.message))?;
                body["route_kind"] = json!("tailcat");
                body["route_client_key"] = json!(key);
                tunnel = Some(control_plane::tailcat::Endpoint::Client(link));
            }
            Some(line) => {
                let p = self.control.get(line)?;
                if p.source_kind != "self_hosted" || p.capabilities["features"]["relay"] != true {
                    return Err(Error::new("relay_unavailable", "所选自建线路没有启用 TURN"));
                }
                body["route_kind"] = json!("sponsored");
                body["route_audience"] = json!(p.instance);
                provider = Some(p);
            }
            None => {}
        }
        let key = match idempotency {
            Some(key) => {
                control_plane::hex_bytes::<16>(&key)?;
                key
            }
            None => control_plane::random_id()?,
        };
        let session = profile.mutation("POST", "/v0/sessions", body, Some(key), &profile.cancel)?;
        let id = control_plane::text(&session, "session_id")?;
        let connect = || {
            grant.check(&session)?;
            if session["authorization_method"] != "account_device_code"
                || session["state"] != "accepted"
                || session["initiator"]["device_id"] != profile.device["device_id"]
                || session["initiator"]["identity_key"] != profile.device["identity_key"]
            {
                return Err(Error::new(
                    "authorization_denied",
                    "服务端未核实本次协助身份",
                ));
            }
            let peer = &session["target"];
            let key = control_plane::decode::<32>(control_plane::text(
                &peer["identity_key"],
                "public_key",
            )?)?;
            let target = control_plane::text(peer, "device_id")?;
            if target == self.identity.device_id() || key == self.identity.public_key() {
                return Err(Error::new("self_target", "不能远控本机"));
            }
            if ornova::identity::hex(&ornova::identity::device_id(&key)) != target {
                return Err(Error::new("identity_changed", "协助目标与设备公钥不符"));
            }
            if session["assist_challenge_id"].as_str().is_none() {
                return Err(Error::new("permission_denied", "主服务未绑定本次设备邀请"));
            }
            control_plane::polling::store_session(&profile, session.clone())?;
            profile.state.lock().map_err(|_| Error::io())?.polling_until =
                control_plane::now()? + 120;
            let owner = provider
                .map(|p| control_plane::sponsored::Owner::acquire(p, &profile, &session))
                .transpose()?
                .map(std::sync::Arc::new);
            self.start_control_at(
                Selection {
                    profile: profile.clone(),
                    relay: false,
                    target_device_id: target.into(),
                    expected_key: key,
                    grant,
                    route_id: control_plane::random_id()?,
                    is_host: false,
                    owner,
                    tailcat: tunnel,
                    session_id: Some(id.into()),
                    bind_addr: crate::default_bind(),
                    advertise_addr: None,
                },
                true,
                Some(epoch),
            )
        };
        let result = connect();
        if result.is_err() {
            let _ = profile.close_session(id, "connect_failed");
        }
        result
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_complete_live_invitations_grant_host_access() {
        let challenge = "1234567890abcdef1234567890abcdef";
        let invite = json!({
            "assist_id":"123456789", "verification_code":"A123456789",
            "challenge_id":challenge, "expires_at":120
        });
        assert_eq!(
            checked_invitation(&invite, 119).unwrap(),
            (challenge.to_owned(), 120)
        );
        assert_eq!(
            checked_invitation(&invite, 120).unwrap_err().code,
            "device_offline"
        );
        for (field, bad) in [
            ("assist_id", json!("abcdefghi")),
            ("verification_code", json!("bad")),
            ("challenge_id", json!("")),
            ("expires_at", Value::Null),
            ("expires_at", json!(221)),
        ] {
            let mut value = invite.clone();
            value[field] = bad;
            assert_eq!(
                checked_invitation(&value, 100).unwrap_err().code,
                "invalid_response"
            );
        }
        let legacy =
            json!({"challenge_id":challenge, "verification_code":"A123456789", "expires_at":120});
        assert_eq!(
            checked_invitation(&legacy, 100).unwrap_err().code,
            "assistance_unavailable"
        );
    }
}
