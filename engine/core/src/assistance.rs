// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    Engine, Error, Result,
    control_plane::{self, SessionGrant, transport::Selection},
};
use serde_json::{Value, json};

impl Engine {
    pub(super) fn start_assistance(
        &self,
        profile_id: &str,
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
        let profile = self.control.get(profile_id)?;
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
            if target == self.identity.device_id()
                || ornova::identity::hex(&ornova::identity::device_id(&key)) != target
            {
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
