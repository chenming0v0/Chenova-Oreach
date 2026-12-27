// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    lease_state::{ServerClock, SessionAuthorization},
    material, number, text, AuthenticatedSessionRef, Profile, SessionGrant,
};
use crate::{coordination, session, Error, Result};
use ornova::{CancelHandle, DirectSession, Identity};
use serde_json::{json, Value};
use std::{
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc, Mutex,
    },
    time::{Duration, Instant},
};

pub(crate) struct Selection {
    pub profile: Arc<Profile>,
    pub relay: bool,
    pub target_device_id: String,
    pub expected_key: [u8; 32],
    pub grant: SessionGrant,
    pub route_id: String,
    pub session_id: Option<String>,
    pub is_host: bool,
    pub tailcat: Option<super::tailcat::Endpoint>,
    pub owner: Option<Arc<super::sponsored::Owner>>,
    pub bind_addr: String,
    pub advertise_addr: Option<String>,
}
type StartResult = (session::Worker, mpsc::Receiver<Result<Value>>);
pub(crate) type ReferenceSlot = Arc<Mutex<Option<AuthenticatedSessionRef>>>;
pub(crate) fn start(
    identity: Identity,
    selection: Selection,
    snapshot: session::Snapshot,
    reference: ReferenceSlot,
    media: Option<crate::media::MediaManager>,
    media_slot: crate::media::TransportSlot,
) -> Result<StartResult> {
    let cancel = Arc::new(AtomicBool::new(false));
    let signal = cancel.clone();
    let transport_cancel = CancelHandle::new();
    let transport_signal = transport_cancel.clone();
    let (commands, receiver) = mpsc::sync_channel(8);
    let (reply, result) = mpsc::sync_channel(1);
    let p = selection.profile.clone();
    p.cancel_transport();
    p.established.store(false, Ordering::Release);
    *p.active_session.lock().map_err(|_| Error::io())? = selection.session_id.clone();
    session::publish(
        &snapshot,
        json!({"status":"connecting","route_id":selection.route_id,"profile_id":p.source.profile_id}),
    );
    *p.transport.lock().map_err(|_| Error::io())? =
        Some((cancel.clone(), transport_cancel.clone()));
    let join = std::thread::Builder::new()
        .name("oreach-coordination".into())
        .spawn(move || {
            let mut tailcat_link = None;
            let outcome = establish(
                &mut tailcat_link,
                &identity,
                &selection,
                &signal,
                &transport_signal,
                &snapshot,
            );
            match outcome {
                Ok((transport, authorization, relay))
                    if !signal.load(Ordering::Acquire) && p.check().is_ok() =>
                {
                    let result = super::established::serve(
                        transport,
                        authorization,
                        &selection,
                        signal.clone(),
                        receiver,
                        &snapshot,
                        &reference,
                        media.as_ref(),
                        &media_slot,
                        &reply,
                        relay.as_ref(),
                    );
                    if let Err(error) = result {
                        if !signal.load(Ordering::Acquire) {
                            session::failed(&snapshot, &error);
                        }
                        let _ = reply.send(Err(error));
                    }
                }
                Ok(_) => {
                    let _ = reply.send(Err(Error::new("cancelled", "连接已取消")));
                }
                Err(e) => {
                    eprintln!("协调连接结束: {}", e.code);
                    if !signal.load(Ordering::Acquire) {
                        session::failed(&snapshot, &e);
                    }
                    let _ = reply.send(Err(e));
                }
            }
            p.established.store(false, Ordering::Release);
            signal.store(true, Ordering::Release);
            transport_signal.cancel();
            {
                let mut reference = reference.lock().unwrap_or_else(|e| e.into_inner());
                if reference
                    .as_ref()
                    .is_some_and(|r| r.route_id() == selection.route_id)
                {
                    *reference = None;
                }
            }
            {
                let mut active = p.active_reference.lock().unwrap_or_else(|e| e.into_inner());
                if active
                    .as_ref()
                    .is_some_and(|r| r.route_id() == selection.route_id)
                {
                    if let Some(old) = active.take() {
                        old.revoke();
                    }
                }
            }
            if let Some(id) = p
                .active_session
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .take()
            {
                // 本地取消先完成；关闭HTTP独立执行，最多10秒且不阻塞worker退出。
                let close_p = p.clone();
                let _ = std::thread::Builder::new()
                    .name("oreach-control-close".into())
                    .spawn(move || {
                        if selection.grant == SessionGrant::MediaSession {
                            let _ = super::renewal::revoke_remote(&close_p, &id);
                        } else {
                            let _ = close_p.close_session(&id, "user_cancelled");
                        }
                    });
            }
            let mut s = snapshot.lock().unwrap_or_else(|e| e.into_inner());
            if s["route_id"] == selection.route_id {
                *s = json!({"status":"idle"});
            }
        })
        .map_err(|_| Error::io())?;
    Ok((
        session::Worker {
            cancel,
            transport_cancel,
            commands,
            join,
        },
        result,
    ))
}
fn pause(cancel: &AtomicBool, p: &Profile, duration: Duration) -> Result<()> {
    let deadline = Instant::now() + duration;
    while Instant::now() < deadline {
        p.check()?;
        if cancel.load(Ordering::Acquire) {
            return Err(Error::new("cancelled", "连接已取消"));
        }
        std::thread::sleep(Duration::from_millis(25));
    }
    Ok(())
}

fn request_punch_grant(
    p: &Profile,
    session_id: &str,
    session: &Value,
    clock: ServerClock,
    cancel: &AtomicBool,
    transport_cancel: &CancelHandle,
) -> Result<Option<super::candidates::PunchGrant>> {
    if cancel.load(Ordering::Acquire) || transport_cancel.is_cancelled() {
        return Err(Error::new("cancelled", "连接已取消"));
    }
    let expected_device_id = text(&p.device, "device_id")?;
    let probe_public_key = match super::candidates::new_probe_public_key() {
        Ok(key) => key,
        Err(_) => {
            p.check()?;
            return Ok(None);
        }
    };
    let path = format!("/v0/sessions/{session_id}/punch_grants");
    let response = match p.api_cancel(
        "POST",
        &path,
        Some(json!({"probe_public_key":probe_public_key})),
        None,
        cancel,
    ) {
        Ok(value) => value,
        Err(error) => {
            if cancel.load(Ordering::Acquire)
                || transport_cancel.is_cancelled()
                || error.code == "cancelled"
            {
                return Err(Error::new("cancelled", "连接已取消"));
            }
            if matches!(
                error.code.as_str(),
                "session_expired"
                    | "state_conflict"
                    | "authorization_denied"
                    | "permission_denied"
                    | "unauthorized"
                    | "forbidden"
                    | "identity_changed"
                    | "not_found"
            ) {
                return Err(error);
            }
            p.check()?;
            return Ok(None);
        }
    };
    let mut response = response;
    match super::candidates::PunchGrant::from_response(
        &mut response,
        session,
        session_id,
        expected_device_id,
        clock.lower(),
        clock.upper(),
    ) {
        Ok(grant) => Ok(Some(grant)),
        Err(_) => {
            if cancel.load(Ordering::Acquire) || transport_cancel.is_cancelled() {
                return Err(Error::new("cancelled", "连接已取消"));
            }
            p.check()?;
            Ok(None)
        }
    }
}

fn establish(
    tailcat_link: &mut Option<oreach_tunnel::AssistLink>,
    identity: &Identity,
    s: &Selection,
    cancel: &Arc<AtomicBool>,
    transport_cancel: &CancelHandle,
    snapshot: &session::Snapshot,
) -> Result<(
    DirectSession,
    SessionAuthorization,
    Option<super::relay::Lifetime>,
)> {
    let mut host_admitted = false;
    establish_path(
        tailcat_link,
        identity,
        s,
        cancel,
        transport_cancel,
        snapshot,
        &mut host_admitted,
    )
    .or_else(|error| {
        if (s.is_host && !host_admitted)
            || cancel.load(Ordering::Acquire)
            || !matches!(
                error.code.as_str(),
                "timeout" | "punch_timeout" | "handshake_timeout" | "unavailable" | "io"
            )
        {
            return Err(error);
        }
        let Some(id) = &s.session_id else {
            return Err(error);
        };
        let path = format!("/v0/sessions/{id}");
        let current = s.profile.api_cancel("GET", &path, None, None, cancel)?;
        if current["route_kind"] != "sponsored" || current["state"] != "accepted" {
            return Err(error);
        }
        s.profile.api_cancel(
            "POST",
            &format!("{path}/fallback"),
            Some(json!({})),
            None,
            cancel,
        )?;
        establish_path(
            tailcat_link,
            identity,
            s,
            cancel,
            transport_cancel,
            snapshot,
            &mut host_admitted,
        )
    })
}
fn establish_path(
    tailcat_link: &mut Option<oreach_tunnel::AssistLink>,
    identity: &Identity,
    s: &Selection,
    cancel: &Arc<AtomicBool>,
    transport_cancel: &CancelHandle,
    snapshot: &session::Snapshot,
    host_admitted: &mut bool,
) -> Result<(
    DirectSession,
    SessionAuthorization,
    Option<super::relay::Lifetime>,
)> {
    let p = &s.profile;
    let target = s.is_host;
    if s.relay && s.grant != SessionGrant::MediaSession {
        return Err(Error::new("permission_denied", "诊断不可选择媒体中继"));
    }
    // 选线后的账号失效不得继续使用尚有效的设备token建立新会话。
    let account = p.source.request(
        "GET",
        "/v0/account",
        Some(&p.account_token()),
        None,
        None,
        cancel,
        None,
    )?;
    if account["account_id"] != p.account["account_id"] {
        return Err(Error::new("unauthorized", "线路账号已变化"));
    }
    let clock_sent = Instant::now();
    let capabilities =
        p.source
            .request("GET", "/v0/capabilities", None, None, None, cancel, None)?;
    if capabilities["server_instance_id"] != p.instance {
        p.stop();
        return Err(Error::new(
            "identity_changed",
            "控制面实例已变化，请重新登记",
        ));
    }
    let clock = ServerClock::new(clock_sent, number(&capabilities, "server_time")?);
    let mut value = if let Some(id) = &s.session_id {
        p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?
    } else {
        p.create(&s.target_device_id, s.grant, super::random_id()?, cancel)?
    };
    let id = text(&value, "session_id")?.to_owned();
    *p.active_session.lock().map_err(|_| Error::io())? = Some(id.clone());
    if target && !*host_admitted {
        if s.session_id.as_deref() != Some(id.as_str()) {
            return Err(Error::new("permission_denied", "批准会话ID与返回值不一致"));
        }
        p.approved
            .lock()
            .map_err(|_| Error::io())?
            .get_mut(&id)
            .ok_or_else(|| Error::new("permission_denied", "没有本机明确批准的会话"))?
            .consume(&value, s.expected_key, s.grant)?;
        *host_admitted = true;
    }
    session::publish(
        snapshot,
        json!({"status":"awaiting_approval","control_session_id":id,"route_id":s.route_id,"profile_id":p.source.profile_id}),
    );
    let deadline = Instant::now() + Duration::from_secs(80);
    loop {
        if value["session_id"] != id {
            return Err(Error::new("permission_denied", "会话ID发生变化"));
        }
        material::validate(
            &value,
            identity,
            target,
            &s.expected_key,
            s.grant,
            clock.upper(),
        )?;
        if value["state"] == "accepted" {
            break;
        }
        if Instant::now() >= deadline {
            return Err(Error::timeout());
        }
        pause(cancel, p, Duration::from_secs(4))?;
        value = p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?;
    }
    // 此处固定的是协调截止；媒体授权的滚动期限由共享引用执行。
    let accepted_expiry = material::coordination_expiry(&value)?;
    // 已接受后的候选和握手阶段同样接受邮箱终态取消。
    p.established.store(true, Ordering::Release);
    while value["route_kind"] == "sponsored" && value["route_offer"].is_null() {
        if Instant::now() >= deadline {
            return Err(Error::timeout());
        }
        pause(cancel, p, Duration::from_millis(300))?;
        value = p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?;
        material::validate(
            &value,
            identity,
            target,
            &s.expected_key,
            s.grant,
            clock.upper(),
        )?;
    }
    let sponsored = value["route_kind"] == "sponsored";
    let use_relay = s.relay || value["route_relay"] == true;
    let generation = if sponsored && use_relay { 2 } else { 1 };
    let mut relay = if use_relay {
        Some(super::relay::prepare(
            p.clone(),
            identity,
            &value,
            clock,
            cancel,
            transport_cancel.clone(),
        )?)
    } else {
        None
    };
    let mut socket = None;
    let mut tunnel_peer = None;
    let candidates = if value["route_kind"] == "tailcat" {
        let endpoint = s
            .tailcat
            .as_ref()
            .ok_or_else(|| Error::new("unsupported", "临时 TS 线路不可用"))?;
        let udp = std::net::UdpSocket::bind((std::net::Ipv4Addr::LOCALHOST, 0))
            .map_err(|_| Error::io())?;
        let port = udp.local_addr().map_err(|_| Error::io())?.port();
        let (link, local) = endpoint.open(p, &id, &value, port, cancel)?;
        *tailcat_link = Some(link);
        tunnel_peer = Some(local);
        socket = Some(udp);
        vec![
            json!({"kind":"host","transport":"udp","address":"127.0.0.1","port":port,"expires_at":(clock.lower()+55).min(accepted_expiry)}),
        ]
    } else if let Some(prepared) = &relay {
        vec![super::relay::candidate(prepared, &value, clock)?]
    } else {
        let (udp, addr) = material::socket(&s.bind_addr, s.advertise_addr.as_deref())?;
        let session_expiry = accepted_expiry.min(number(&value, "expires_at")?);
        let mut gathered = if sponsored {
            vec![
                json!({"kind":"host","transport":"udp","address":addr.ip().to_string(),"port":addr.port(),"expires_at":session_expiry.min(clock.lower()+55)}),
            ]
        } else {
            super::candidates::gather(p, &udp, addr, session_expiry, clock.lower(), cancel)?
        };
        if sponsored {
            if let Ok(server) = super::sponsored::stun(&value["route_offer"], cancel) {
                if let Ok(mapped) = ornova::stun::discover(&udp, server, Duration::from_millis(350))
                {
                    let address = mapped.ip().to_string();
                    if gathered.len() < 8
                        && !gathered
                            .iter()
                            .any(|item| item["address"] == address && item["port"] == mapped.port())
                    {
                        gathered.push(json!({"kind":"srflx","transport":"udp","address":address,"port":mapped.port(),"expires_at":session_expiry.min(clock.lower()+55)}));
                    }
                }
            }
        } else if super::candidates::punch_enabled(s.grant, use_relay, &capabilities) {
            if let Some(grant) =
                request_punch_grant(p, &id, &value, clock, cancel, transport_cancel)?
            {
                let result = super::candidates::ticketed_candidate(
                    &udp,
                    addr,
                    &grant,
                    session_expiry,
                    clock,
                    cancel,
                    transport_cancel,
                );
                drop(grant);
                match result {
                    Ok(candidate) => gathered.extend(candidate),
                    Err(error) => {
                        if error.code == "cancelled"
                            || cancel.load(Ordering::Acquire)
                            || transport_cancel.is_cancelled()
                        {
                            return Err(error);
                        }
                        p.check()?;
                    }
                }
            }
        }
        socket = Some(udp);
        gathered
    };
    let body = json!({"candidate_generation":generation,"candidates":candidates,"transport_identity":identity.transport_identity().map_err(oreach_mini_backend::failure)?});
    let receipt = p.mutation(
        "PUT",
        &format!("/v0/sessions/{id}/candidates"),
        body,
        None,
        cancel,
    )?;
    if receipt["session_id"] != id || receipt["candidate_generation"] != generation {
        return Err(Error::new("invalid_response", "候选发布回执不匹配"));
    }
    let candidate_deadline = if sponsored && !use_relay {
        Instant::now() + Duration::from_secs(10)
    } else {
        deadline
    };
    let mut material = loop {
        p.check()?;
        value = p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?;
        if value["session_id"] != id {
            return Err(Error::new("permission_denied", "会话ID发生变化"));
        }
        material::validate(
            &value,
            identity,
            target,
            &s.expected_key,
            s.grant,
            clock.upper(),
        )?;
        if material::coordination_expiry(&value)? != accepted_expiry {
            return Err(Error::new("permission_denied", "已批准协调截止发生变化"));
        }
        if sponsored && !use_relay && value["route_relay"] == true {
            return Err(Error::timeout());
        }
        if let Some(material) =
            material::materials_for_path(&value, s.grant, clock.upper(), use_relay)?
        {
            break material;
        }
        if Instant::now() >= candidate_deadline {
            return Err(Error::timeout());
        }
        pause(cancel, p, Duration::from_secs(1))?;
    };
    if cancel.load(Ordering::Acquire) {
        return Err(Error::new("cancelled", "连接已取消"));
    }
    if let Some(local) = tunnel_peer {
        // 公钥与准入仍来自主服务。隧道地址由本机已连接的 Tailcat 句柄给出。
        material.initiator_candidates = vec![local];
        material.approved.responder_candidates = vec![ornova::invite::Candidate {
            kind: "host".into(),
            family: 4,
            ip: local.ip(),
            port: local.port(),
        }];
    }
    let authorization = SessionAuthorization::new(&value, !target, s.grant, clock)?;
    super::wipe_json(&mut value);
    let budget = clock
        .deadline(material.approved.expires_at)?
        .saturating_duration_since(Instant::now())
        .min(Duration::from_secs(8));
    if budget.is_zero() {
        return Err(Error::new("session_expired", "候选或准入已过期"));
    }
    session::publish(
        snapshot,
        json!({"status":"connecting","route_id":s.route_id,"control_session_id":id,"profile_id":p.source.profile_id}),
    );
    let profile = if s.grant == SessionGrant::MediaSession {
        ornova::MediaControlProfile::StreamV2
    } else {
        ornova::MediaControlProfile::Legacy
    };
    let mut lifetime = None;
    let session = if let Some(prepared) = relay.take() {
        p.registry.claim(material.approved.context_id)?;
        let invitation = material.approved.invitation()?;
        let result = if target {
            let peer = material
                .initiator_transport
                .peer_trust(material.initiator_key)
                .map_err(oreach_mini_backend::failure)?;
            let address = *material
                .initiator_candidates
                .first()
                .ok_or_else(|| Error::invalid("缺少对端中继候选"))?;
            prepared.allocation.accept_with_profile(
                identity.clone(),
                invitation,
                peer,
                address,
                budget,
                profile,
            )
        } else {
            let address = material
                .approved
                .responder_candidates
                .first()
                .ok_or_else(|| Error::invalid("缺少对端中继候选"))?
                .address();
            prepared.allocation.connect_with_profile(
                identity.clone(),
                invitation,
                address,
                material.approved.session_id,
                s.expected_key,
                budget,
                profile,
            )
        };
        let session = result.map_err(oreach_mini_backend::failure)?;
        lifetime = Some(prepared.lifetime);
        session
    } else if target {
        let mut listener = p.registry.listener_with_profile(
            identity.clone(),
            socket.take().ok_or_else(Error::unavailable)?,
            &material.approved,
            material.initiator_key,
            &material.initiator_transport,
            material.initiator_candidates,
            profile,
        )?;
        let native_cancel = listener.cancel_handle();
        *p.transport.lock().map_err(|_| Error::io())? =
            Some((cancel.clone(), native_cancel.clone()));
        let end = Instant::now() + budget;
        loop {
            if cancel.load(Ordering::Acquire) || transport_cancel.is_cancelled() {
                native_cancel.cancel();
                return Err(Error::new("cancelled", "连接已取消"));
            }
            p.check()?;
            if Instant::now() >= end {
                return Err(Error::timeout());
            }
            match listener.accept(Duration::from_millis(100)) {
                Ok(session) => break session,
                Err(e) if matches!(e.code(), "timeout" | "handshake_timeout" | "punch_timeout") => {
                    continue;
                }
                Err(_) => return Err(Error::new("authorization_denied", "协调握手失败")),
            }
        }
    } else {
        p.registry.claim(material.approved.context_id)?;
        coordination::connect_with_profile(
            identity.clone(),
            socket.take().ok_or_else(Error::unavailable)?,
            &material.approved,
            s.expected_key,
            budget,
            transport_cancel.clone(),
            profile,
        )?
    };
    if session.grant() != s.grant.transport() || session.grant() != material.approved.grant {
        return Err(Error::new(
            "authorization_denied",
            "TLS授权与邀请业务权限不一致",
        ));
    }
    if session.session_id() != id {
        return Err(Error::new("authorization_denied", "TLS会话授权ID不匹配"));
    }
    if session.peer_public_key() != s.expected_key {
        return Err(Error::new("identity_changed", "TLS认证身份与选线不一致"));
    }
    Ok((session, authorization, lifetime))
}

// 诊断调用链保留在控制面transport模块，媒体分支不调用此入口。
pub(super) fn serve_diagnostic(
    transport: DirectSession,
    receiver: mpsc::Receiver<session::Command>,
    signal: Arc<AtomicBool>,
    snapshot: session::Snapshot,
) {
    session::serve(transport, receiver, signal, snapshot);
}
