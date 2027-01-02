// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control_plane::{self, transport::Selection},
    Engine, Error, Result,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::atomic::AtomicBool;

#[derive(Deserialize)]
struct AssistIdentity {
    account_id: String,
    device_id: String,
    instance_id: String,
}

impl AssistIdentity {
    fn check(&self, profile: &control_plane::Profile) -> Result<()> {
        if profile.instance != self.instance_id
            || profile.account["account_id"] != self.account_id
            || profile.device["device_id"] != self.device_id
        {
            return Err(Error::new("source_mismatch", "协助来源已变化，请重新连接"));
        }
        profile.check()
    }
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum Input {
    Register {
        source: control_plane::Source,
        token: Option<String>,
        username: Option<String>,
        password: Option<String>,
        display_name: String,
        platform: String,
        #[serde(default)]
        same_account_host: bool,
    },
    Status {
        profile_id: String,
    },
    List {
        profile_id: String,
        cursor: Option<String>,
    },
    Listen {
        profile_id: String,
        listen_window_seconds: u64,
    },
    StopListening {
        profile_id: String,
    },
    VerifyAssistCode {
        profile_id: String,
        expected_identity: Option<AssistIdentity>,
        target_assist_id: String,
        target_device_code: String,
    },
    IssueAssistCode {
        profile_id: String,
        expected_identity: Option<AssistIdentity>,
        #[serde(default)]
        disable: bool,
        custom_code: Option<String>,
        #[serde(default)]
        custom_only: bool,
    },
    Sessions {
        profile_id: String,
    },
    Accept {
        profile_id: String,
        session_id: String,
        expected_revision: u64,
        #[serde(default)]
        expected_grant: control_plane::SessionGrant,
        #[serde(default)]
        relay: bool,
        expected_peer_public_key: String,
        user_confirmed: bool,
        idempotency_key: String,
        bind_addr: Option<String>,
        advertise_addr: Option<String>,
    },
    Assist {
        profile_id: String,
        expected_identity: Option<AssistIdentity>,
        #[serde(alias = "target_username")]
        target_assist_id: String,
        target_device_code: String,
        route_profile_id: Option<String>,
        idempotency_key: Option<String>,
    },
    JoinSameAccount {
        profile_id: String,
        session_id: String,
        expected_revision: u64,
        expected_peer_public_key: String,
        bind_addr: Option<String>,
        advertise_addr: Option<String>,
    },
    Reject {
        profile_id: String,
        session_id: String,
        expected_revision: u64,
        idempotency_key: String,
    },
    Close {
        profile_id: String,
        session_id: String,
        reason: String,
    },
    Logout {
        profile_id: String,
        refresh_token: Option<String>,
    },
    Revoke {
        profile_id: String,
        device_id: String,
    },
}
impl Engine {
    pub(crate) fn devices(&self, payload: &str) -> Result<Value> {
        let input: Input = crate::parse(payload)?;
        match input {
            Input::Register {
                source,
                token,
                username,
                password,
                display_name,
                platform,
                same_account_host,
            } => {
                let registered = self.control.register(
                    &self.identity,
                    control_plane::profile::Registration {
                        source,
                        token,
                        username,
                        password,
                        display_name,
                        platform,
                        same_account_host,
                    },
                )?;
                self.refresh_tailnet_bindings();
                Ok(registered)
            }
            Input::Status { profile_id } => Ok(self.control.get(&profile_id)?.public()),
            Input::List { profile_id, cursor } => {
                let p = self.control.get(&profile_id)?;
                p.api(
                    "GET",
                    &control_plane::polling::page_path("/v0/devices", cursor.as_deref()),
                    None,
                    None,
                )
            }
            Input::Listen {
                profile_id,
                listen_window_seconds,
            } => self
                .control
                .get(&profile_id)?
                .listen_window(listen_window_seconds),
            Input::StopListening { profile_id } => self.control.get(&profile_id)?.stop_listening(),
            Input::VerifyAssistCode {
                profile_id,
                expected_identity,
                target_assist_id,
                target_device_code,
            } => {
                let p = self.control.get(&profile_id)?;
                if let Some(expected) = expected_identity {
                    expected.check(&p)?;
                }
                p.api(
                    "POST",
                    &format!("/v0/devices/{}/assist_code", self.identity.device_id()),
                    Some(json!({"target_assist_id":target_assist_id,"target_device_code":target_device_code})),
                    None,
                )
            }
            Input::IssueAssistCode {
                profile_id,
                expected_identity,
                disable,
                custom_code,
                custom_only,
            } => {
                let p = self.control.get(&profile_id)?;
                if let Some(expected) = expected_identity {
                    expected.check(&p)?;
                }
                let path = format!("/v0/devices/{}/assist_code", self.identity.device_id());
                // 关闭和换码先撤销旧的本机授权。请求失败或响应不完整时不再接受旧码。
                let mut local = p.assist_invitation.lock().map_err(|_| Error::io())?;
                local.take();
                if disable {
                    return p.api("POST", &path, Some(json!({"disable":true})), None);
                }
                if !p.same_account_host || !self.media_manager()?.can_negotiate_host() {
                    return Err(Error::new("unsupported", "本机被控尚未就绪"));
                }
                let body = match custom_code {
                    Some(code) => json!({"custom_code":code,"custom_only":custom_only}),
                    None if custom_only => return Err(Error::invalid("缺少自定义验证码")),
                    None => json!({}),
                };
                let value = p.api("POST", &path, Some(body), None)?;
                *local = Some(crate::assistance::checked_invitation(
                    &value,
                    control_plane::now()?,
                )?);
                Ok(value)
            }
            Input::Sessions { profile_id } => {
                let p = self.control.get(&profile_id)?;
                Ok(json!({"items":p.public()["sessions"]}))
            }
            Input::Accept {
                profile_id,
                session_id,
                expected_revision,
                expected_grant,
                expected_peer_public_key,
                relay,
                user_confirmed,
                idempotency_key,
                bind_addr,
                advertise_addr,
            } => {
                if !user_confirmed {
                    return Err(Error::new("permission_denied", "批准会话需要用户明确确认"));
                }
                let key = control_plane::decode::<32>(&expected_peer_public_key)?;
                let p = self.control.get(&profile_id)?;
                let value = p.decide(
                    &session_id,
                    expected_revision,
                    true,
                    idempotency_key,
                    Some(&expected_peer_public_key),
                    expected_grant,
                )?;
                if p.active_session.lock().map_err(|_| Error::io())?.as_deref() == Some(&session_id)
                {
                    return Ok(value);
                }
                let selection = Selection {
                    profile: p,
                    relay,
                    target_device_id: control_plane::text(&value["initiator"], "device_id")?.into(),
                    expected_key: key,
                    grant: expected_grant,
                    route_id: control_plane::random_id()?,
                    session_id: Some(session_id),
                    is_host: true,
                    owner: None,
                    tailcat: None,
                    bind_addr: bind_addr.unwrap_or_else(crate::default_bind),
                    advertise_addr,
                };
                if let Err(error) = self.start_control(selection, false) {
                    let p = self.control.get(&profile_id)?;
                    let _ = p.close_session(
                        value["session_id"].as_str().unwrap_or_default(),
                        "connect_failed",
                    );
                    return Err(error);
                }
                Ok(value)
            }
            Input::Assist {
                profile_id,
                expected_identity,
                target_assist_id,
                target_device_code,
                route_profile_id,
                idempotency_key,
            } => {
                let profile = self.control.get(&profile_id)?;
                if let Some(expected) = expected_identity {
                    expected.check(&profile)?;
                }
                self.start_assistance(
                    profile,
                    &target_assist_id,
                    &target_device_code,
                    route_profile_id.as_deref(),
                    idempotency_key,
                )
            }
            Input::JoinSameAccount {
                profile_id,
                session_id,
                expected_revision,
                expected_peer_public_key,
                bind_addr,
                advertise_addr,
            } => {
                if !self.media_manager()?.can_negotiate_host() {
                    return Err(Error::new("unsupported", "本机媒体共享尚未就绪"));
                }
                let profile = self.control.get(&profile_id)?;
                let value = profile.authorize_same_account_host(
                    &session_id,
                    expected_revision,
                    &expected_peer_public_key,
                )?;
                let selection = Selection {
                    profile: profile.clone(),
                    relay: false,
                    target_device_id: control_plane::text(&value["initiator"], "device_id")?.into(),
                    expected_key: control_plane::decode(&expected_peer_public_key)?,
                    grant: control_plane::SessionGrant::MediaSession,
                    route_id: control_plane::random_id()?,
                    session_id: Some(session_id.clone()),
                    is_host: true,
                    owner: None,
                    tailcat: if value["route_kind"] == "tailcat" {
                        Some(control_plane::tailcat::Endpoint::Host(
                            self.tunnel.assist_engine()?,
                        ))
                    } else {
                        None
                    },
                    bind_addr: bind_addr.unwrap_or_else(crate::default_bind),
                    advertise_addr,
                };
                if let Err(error) = self.start_control(selection, false) {
                    let _ = profile.close_session(&session_id, "connect_failed");
                    return Err(error);
                }
                Ok(value)
            }
            Input::Reject {
                profile_id,
                session_id,
                expected_revision,
                idempotency_key,
            } => self.control.get(&profile_id)?.decide(
                &session_id,
                expected_revision,
                false,
                idempotency_key,
                None,
                control_plane::SessionGrant::DiagnosticEcho,
            ),
            Input::Close {
                profile_id,
                session_id,
                reason,
            } => self
                .control
                .get(&profile_id)?
                .close_session(&session_id, &reason),
            Input::Logout {
                profile_id,
                refresh_token,
            } => self.control.logout(&profile_id, refresh_token),
            Input::Revoke {
                profile_id,
                device_id,
            } => {
                control_plane::hex_bytes::<32>(&device_id)?;
                let p = self.control.get(&profile_id)?;
                if p.device["device_id"] == device_id {
                    return self.control.revoke_self(&profile_id);
                } else {
                    let reference = self.authenticated.lock().map_err(|_| Error::io())?.clone();
                    if reference.as_ref().is_some_and(|r| {
                        r.peer_device_id() == device_id
                            && r.profile.upgrade().is_some_and(|q| q.epoch == p.epoch)
                    }) {
                        p.cancel_transport();
                    }
                }
                p.source.request(
                    "DELETE",
                    &format!("/v0/devices/{device_id}"),
                    Some(&p.account_token()),
                    None,
                    None,
                    &AtomicBool::new(false),
                    None,
                )?;
                Ok(json!({"revoked":true}))
            }
        }
    }
    pub(crate) fn start_control(&self, selection: Selection, wait: bool) -> Result<Value> {
        self.start_control_at(selection, wait, None)
    }
    pub(super) fn start_control_at(
        &self,
        selection: Selection,
        wait: bool,
        expected_epoch: Option<u64>,
    ) -> Result<Value> {
        let media = if selection.grant == control_plane::SessionGrant::MediaSession {
            if selection.expected_key == self.identity.public_key()
                || selection.target_device_id == self.identity.device_id()
            {
                return Err(Error::new("self_target", "不能远控本机"));
            }
            Some(self.media_manager()?)
        } else {
            None
        };
        let (result, cancel, transport_cancel) = {
            let mut worker = self.active()?;
            if expected_epoch.is_some_and(|epoch| {
                self.connection_epoch
                    .load(std::sync::atomic::Ordering::Acquire)
                    != epoch
            }) {
                return Err(Error::new("cancelled", "协助请求已取消"));
            }
            if selection.session_id.is_some()
                && *selection
                    .profile
                    .active_session
                    .lock()
                    .map_err(|_| Error::io())?
                    == selection.session_id
                && worker
                    .as_ref()
                    .is_some_and(|w| !w.cancel.load(std::sync::atomic::Ordering::Acquire))
            {
                return Ok(json!({"status":"connecting"}));
            }
            self.connection_epoch
                .fetch_add(1, std::sync::atomic::Ordering::AcqRel);
            self.tunnel.cancel();
            Self::stop(&mut worker)?;
            self.clear_tunnel_socket();
            let (started, result) = control_plane::transport::start(
                self.identity.clone(),
                selection,
                self.snapshot.clone(),
                self.authenticated.clone(),
                media,
                self.media_transport.clone(),
            )?;
            let cancel = started.cancel.clone();
            let transport_cancel = started.transport_cancel.clone();
            *worker = Some(started);
            (result, cancel, transport_cancel)
        };
        if !wait {
            return Ok(json!({"status":"connecting"}));
        }
        let connected = match result.recv_timeout(std::time::Duration::from_secs(85)) {
            Ok(value) => value?,
            Err(_) => {
                cancel.store(true, std::sync::atomic::Ordering::Release);
                transport_cancel.cancel();
                if let Ok(mut worker) = self.active() {
                    if worker
                        .as_ref()
                        .is_some_and(|w| std::sync::Arc::ptr_eq(&w.cancel, &cancel))
                    {
                        let _ = Self::stop(&mut worker);
                    }
                }
                return Err(Error::timeout());
            }
        };
        let _worker = self.active()?;
        if self.status() != connected {
            return Err(Error::new("cancelled", "连接已取消"));
        }
        Ok(connected)
    }
}
