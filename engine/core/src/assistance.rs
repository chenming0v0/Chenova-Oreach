// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control_plane::{self, transport::Selection, SessionGrant},
    Engine, Error, Result,
};
use serde_json::{json, Value};

impl Engine {
    pub(super) fn start_assistance(
        &self,
        profile_id: &str,
        username: &str,
        code: &str,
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
        let session = profile.mutation(
            "POST",
            "/v0/sessions",
            json!({
                "target_username":username, "target_device_code":code,
                "wire_version":ornova::PROTOCOL, "requested_grant":grant
            }),
            Some(control_plane::random_id()?),
            &profile.cancel,
        )?;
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
            self.start_control_at(
                Selection {
                    profile: profile.clone(),
                    relay: false,
                    target_device_id: target.into(),
                    expected_key: key,
                    grant,
                    route_id: control_plane::random_id()?,
                    initiator: true,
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
