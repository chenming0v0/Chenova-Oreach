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

const TOTAL_CONNECT_BUDGET: Duration = Duration::from_secs(65);
const SAME_ACCOUNT_CANDIDATE_WAIT: Duration = Duration::from_secs(25);
const SAME_ACCOUNT_APPROVAL_POLL: Duration = Duration::from_secs(1);
const ASSIST_APPROVAL_WAIT: Duration = Duration::from_secs(80);
const ASSIST_APPROVAL_POLL: Duration = Duration::from_secs(4);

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
struct Attempt {
    native: CancelHandle,
    worker: session::TransportCancel,
    total_deadline: Instant,
    // 只有已核实双方身份和本地授权的 sponsored 直连可以转入中继。
    sponsored_until: Option<u64>,
    // 同账号非 sponsored 直连在双方已交换候选后失败，最多自动重试一次全新的中继会话。
    direct_retry_relay_eligible: bool,
    peer_candidates_seen: bool,
    relay_fallback: bool,
}
impl Attempt {
    fn switch(&mut self, p: &Profile, cancel: &Arc<AtomicBool>, next: CancelHandle) -> Result<()> {
        let mut active = p.transport.lock().map_err(|_| Error::io())?;
        if cancel.load(Ordering::Acquire)
            || !active
                .as_ref()
                .is_some_and(|(flag, _)| Arc::ptr_eq(flag, cancel))
        {
            next.cancel();
            return Err(Error::new("cancelled", "连接已取消"));
        }
        self.worker.replace(next.clone())?;
        *active = Some((cancel.clone(), next.clone()));
        self.native = next;
        Ok(())
    }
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
    let native = CancelHandle::new();
    let transport_cancel = session::TransportCancel::from(native.clone());
    let mut attempt = Attempt {
        native,
        worker: transport_cancel.clone(),
        total_deadline: Instant::now() + TOTAL_CONNECT_BUDGET,
        sponsored_until: None,
        direct_retry_relay_eligible: false,
        peer_candidates_seen: false,
        relay_fallback: false,
    };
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
    *p.transport.lock().map_err(|_| Error::io())? = Some((cancel.clone(), attempt.native.clone()));
    let join = std::thread::Builder::new()
        .name("oreach-coordination".into())
        .spawn(move || {
            let mut tailcat_link = None;
            let outcome = establish(
                &mut tailcat_link,
                &identity,
                &selection,
                &signal,
                &mut attempt,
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
                    oreach_media_api::session_log::record(
                        "engine",
                        "control.connect_failed",
                        &format!(
                            "route_id={} role={} code={} relay_fallback={}",
                            selection.route_id,
                            if selection.is_host { "host" } else { "client" },
                            e.code,
                            attempt.relay_fallback
                        ),
                        true,
                    );
                    if !signal.load(Ordering::Acquire) {
                        session::failed(&snapshot, &e);
                    }
                    let _ = reply.send(Err(e));
                }
            }
            p.established.store(false, Ordering::Release);
            signal.store(true, Ordering::Release);
            attempt.worker.cancel();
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

fn peer_has_candidates(session: &Value, my_device_id: &str) -> bool {
    session["candidate_sets"].as_array().is_some_and(|sets| {
        sets.iter().any(|set| {
            set["device_id"]
                .as_str()
                .is_some_and(|id| id != my_device_id)
                && set["candidates"].as_array().is_some_and(|c| !c.is_empty())
        })
    })
}

fn can_same_account_relay_fallback(attempt: &Attempt, error_code: &str) -> bool {
    attempt.direct_retry_relay_eligible
        && attempt.peer_candidates_seen
        && !attempt.relay_fallback
        && matches!(
            error_code,
            "timeout" | "punch_timeout" | "handshake_timeout" | "unavailable" | "io"
        )
}

fn capped_deadline(now: Instant, total_deadline: Instant, stage_budget: Duration) -> Instant {
    (now + stage_budget).min(total_deadline)
}

fn peer_is_relay_only(session: &Value, my_device_id: &str) -> bool {
    let Some(sets) = session["candidate_sets"].as_array() else {
        return false;
    };
    let Some(peer_set) = sets.iter().find(|set| {
        set["device_id"]
            .as_str()
            .is_some_and(|id| id != my_device_id)
    }) else {
        return false;
    };
    let Some(candidates) = peer_set["candidates"].as_array() else {
        return false;
    };
    !candidates.is_empty() && candidates.iter().all(|c| c["kind"] == "relay")
}

fn establish(
    tailcat_link: &mut Option<oreach_tunnel::AssistLink>,
    identity: &Identity,
    s: &Selection,
    cancel: &Arc<AtomicBool>,
    attempt: &mut Attempt,
    snapshot: &session::Snapshot,
) -> Result<(
    DirectSession,
    SessionAuthorization,
    Option<super::relay::Lifetime>,
)> {
    establish_path(tailcat_link, identity, s, cancel, attempt, snapshot).or_else(|error| {
        if cancel.load(Ordering::Acquire)
            || !matches!(
                error.code.as_str(),
                "timeout" | "punch_timeout" | "handshake_timeout" | "unavailable" | "io"
            )
        {
            return Err(error);
        }
        if attempt.sponsored_until.is_some() {
            let Some(id) = &s.session_id else {
                return Err(error);
            };
            let path = format!("/v0/sessions/{id}");
            let current = s.profile.api_cancel("GET", &path, None, None, cancel)?;
            if current["session_id"] != *id
                || current["route_kind"] != "sponsored"
                || current["state"] != "accepted"
            {
                return Err(error);
            }
            s.profile.api_cancel(
                "POST",
                &format!("{path}/fallback"),
                Some(json!({})),
                None,
                cancel,
            )?;
            // Ornova 会在直连失败时取消原生句柄。新的 TURN 尝试仍受同一 worker 和账号撤销控制。
            attempt.switch(&s.profile, cancel, CancelHandle::new())?;
            return establish_path(tailcat_link, identity, s, cancel, attempt, snapshot);
        }
        if can_same_account_relay_fallback(attempt, &error.code)
            && Instant::now() < attempt.total_deadline
        {
            oreach_media_api::session_log::record(
                "engine",
                "control.relay_fallback",
                &format!("route_id={} reason={}", s.route_id, error.code),
                true,
            );
            session::publish(
                snapshot,
                json!({"status":"relay_fallback","route_id":s.route_id,"profile_id":s.profile.source.profile_id}),
            );
            if let Some(old_id) = s
                .profile
                .active_session
                .lock()
                .ok()
                .and_then(|mut slot| slot.take())
            {
                let close_p = s.profile.clone();
                let _ = std::thread::Builder::new()
                    .name("oreach-control-close-direct".into())
                    .spawn(move || {
                        let _ = super::renewal::revoke_remote(&close_p, &old_id);
                    });
            }
            attempt.relay_fallback = true;
            attempt.direct_retry_relay_eligible = false;
            attempt.peer_candidates_seen = false;
            attempt.switch(&s.profile, cancel, CancelHandle::new())?;
            s.profile.established.store(false, Ordering::Release);
            return establish_path(tailcat_link, identity, s, cancel, attempt, snapshot);
        }
        Err(error)
    })
}
fn establish_path(
    tailcat_link: &mut Option<oreach_tunnel::AssistLink>,
    identity: &Identity,
    s: &Selection,
    cancel: &Arc<AtomicBool>,
    attempt: &mut Attempt,
    snapshot: &session::Snapshot,
) -> Result<(
    DirectSession,
    SessionAuthorization,
    Option<super::relay::Lifetime>,
)> {
    let p = &s.profile;
    let target = s.is_host;
    let transport_cancel = &attempt.native;
    oreach_media_api::session_log::record(
        "engine",
        "control.connect_start",
        &format!(
            "route_id={} role={} relay={} fallback={} profile_id={}",
            s.route_id,
            if target { "host" } else { "client" },
            s.relay || attempt.relay_fallback,
            attempt.relay_fallback,
            p.source.profile_id
        ),
        true,
    );
    if s.grant == SessionGrant::MediaSession && s.expected_key == identity.public_key() {
        return Err(Error::new("self_target", "不能远控本机"));
    }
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
    if s.session_id
        .as_ref()
        .is_some_and(|expected| expected != &id)
        || (target && s.session_id.is_none())
    {
        return Err(Error::new("permission_denied", "批准会话ID与返回值不一致"));
    }
    *p.active_session.lock().map_err(|_| Error::io())? = Some(id.clone());
    if target && attempt.sponsored_until.is_none() {
        p.approved
            .lock()
            .map_err(|_| Error::io())?
            .get_mut(&id)
            .ok_or_else(|| Error::new("permission_denied", "没有本机明确批准的会话"))?
            .consume(&value, s.expected_key, s.grant)?;
    }
    session::publish(
        snapshot,
        json!({"status":"awaiting_approval","control_session_id":id,"route_id":s.route_id,"profile_id":p.source.profile_id}),
    );
    let same_account_media = s.grant == SessionGrant::MediaSession
        && value["route_kind"] != "sponsored"
        && value["route_kind"] != "tailcat";
    let approval_poll = if same_account_media {
        SAME_ACCOUNT_APPROVAL_POLL
    } else {
        ASSIST_APPROVAL_POLL
    };
    let deadline = if same_account_media {
        capped_deadline(
            Instant::now(),
            attempt.total_deadline,
            SAME_ACCOUNT_CANDIDATE_WAIT,
        )
    } else {
        capped_deadline(Instant::now(), attempt.total_deadline, ASSIST_APPROVAL_WAIT)
    };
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
            oreach_media_api::session_log::record(
                "engine",
                "control.approval_timeout",
                &format!("session_id={id} same_account={same_account_media}"),
                true,
            );
            return Err(Error::timeout());
        }
        pause(cancel, p, approval_poll)?;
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
        if value["session_id"] != id || material::coordination_expiry(&value)? != accepted_expiry {
            return Err(Error::new(
                "permission_denied",
                "线路会话或协调截止发生变化",
            ));
        }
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
    let my_device_id = text(&p.device, "device_id")?.to_owned();
    if peer_has_candidates(&value, &my_device_id) {
        attempt.peer_candidates_seen = true;
    }
    if same_account_media {
        session::publish(
            snapshot,
            json!({"status":"awaiting_peer","control_session_id":id,"route_id":s.route_id,"profile_id":p.source.profile_id}),
        );
    }
    let auto_relay_host = !sponsored
        && !s.relay
        && !attempt.relay_fallback
        && value["route_relay"] != true
        && target
        && s.grant == SessionGrant::MediaSession
        && capabilities["features"]["relay"] == true
        && peer_is_relay_only(&value, &my_device_id);
    let mut use_relay =
        s.relay || attempt.relay_fallback || value["route_relay"] == true || auto_relay_host;
    if let Some(until) = attempt.sponsored_until {
        if !sponsored || !use_relay || accepted_expiry != until {
            return Err(Error::new("permission_denied", "中继与本次授权不符"));
        }
    } else if sponsored && !use_relay && s.grant == SessionGrant::MediaSession {
        attempt.sponsored_until = Some(accepted_expiry);
    } else if !sponsored
        && !use_relay
        && !target
        && s.grant == SessionGrant::MediaSession
        && s.session_id.is_none()
        && value["route_kind"] != "tailcat"
        && capabilities["features"]["relay"] == true
    {
        attempt.direct_retry_relay_eligible = true;
    }
    let mut generation = if sponsored && use_relay { 2 } else { 1 };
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
        capped_deadline(
            Instant::now(),
            attempt.total_deadline,
            Duration::from_secs(10),
        )
    } else if same_account_media {
        capped_deadline(
            Instant::now(),
            attempt.total_deadline,
            SAME_ACCOUNT_CANDIDATE_WAIT,
        )
    } else {
        deadline.min(attempt.total_deadline)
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
        if peer_has_candidates(&value, &my_device_id) {
            attempt.peer_candidates_seen = true;
        }
        if sponsored && !use_relay && value["route_relay"] == true {
            return Err(Error::timeout());
        }
        if !sponsored
            && !use_relay
            && target
            && s.grant == SessionGrant::MediaSession
            && value["route_kind"] != "tailcat"
            && capabilities["features"]["relay"] == true
            && peer_is_relay_only(&value, &my_device_id)
        {
            let prepared = super::relay::prepare(
                p.clone(),
                identity,
                &value,
                clock,
                cancel,
                transport_cancel.clone(),
            )?;
            let relay_candidate = super::relay::candidate(&prepared, &value, clock)?;
            generation += 1;
            let body = json!({
                "candidate_generation": generation,
                "candidates": [relay_candidate],
                "transport_identity": identity.transport_identity().map_err(oreach_mini_backend::failure)?
            });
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
            socket = None;
            relay = Some(prepared);
            use_relay = true;
            if Instant::now() >= candidate_deadline {
                return Err(Error::timeout());
            }
            pause(cancel, p, Duration::from_millis(300))?;
            continue;
        }
        if let Some(material) =
            material::materials_for_path(&value, s.grant, clock.upper(), use_relay)?
        {
            attempt.peer_candidates_seen = true;
            break material;
        }
        if Instant::now() >= candidate_deadline {
            oreach_media_api::session_log::record(
                "engine",
                "control.candidate_timeout",
                &format!(
                    "session_id={id} peer_candidates_seen={} relay={use_relay}",
                    attempt.peer_candidates_seen
                ),
                true,
            );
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
    let admission_deadline = clock.deadline(material.approved.expires_at)?;
    let handshake_deadline = admission_deadline.min(Instant::now() + session::CONNECT_TIMEOUT);
    let budget = handshake_deadline.saturating_duration_since(Instant::now());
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
        attempt.switch(p, cancel, native_cancel.clone())?;
        loop {
            if cancel.load(Ordering::Acquire) {
                native_cancel.cancel();
                return Err(Error::new("cancelled", "连接已取消"));
            }
            p.check()?;
            let remaining = handshake_deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(Error::timeout());
            }
            if let Some(session) =
                poll_handshake(listener.accept(remaining.min(Duration::from_millis(100))))?
            {
                break session;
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
    if Instant::now() >= admission_deadline {
        return Err(Error::new("session_expired", "候选或准入已过期"));
    }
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

// 只有短轮询超时可以继续。原生握手超时已经是终态，再次 accept 会掩盖具体错误。
fn poll_handshake<T>(result: ornova::Result<T>) -> Result<Option<T>> {
    match result {
        Ok(session) => Ok(Some(session)),
        Err(ornova::Error::Timeout) => Ok(None),
        Err(e) => Err(oreach_mini_backend::failure(e).into()),
    }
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

#[cfg(test)]
mod tests {
    use super::*;
    use ornova::Error as NativeError;

    #[test]
    fn only_short_accept_timeouts_continue_polling() {
        assert_eq!(poll_handshake(Ok(1)).unwrap(), Some(1));
        assert!(poll_handshake::<()>(Err(NativeError::Timeout))
            .unwrap()
            .is_none());
        for (failure, code) in [
            (NativeError::HandshakeTimeout, "timeout"),
            (NativeError::PunchTimeout, "timeout"),
            (NativeError::Cancelled, "cancelled"),
            (NativeError::AuthorizationDenied, "authorization_denied"),
            (NativeError::Authentication, "identity_changed"),
        ] {
            assert_eq!(poll_handshake::<()>(Err(failure)).unwrap_err().code, code);
        }
    }

    #[test]
    fn peer_is_relay_only_detects_only_pure_relay_peer_candidates() {
        let my_id = "me";
        let relay_only = json!({
            "candidate_sets": [
                {"device_id": "me", "candidates": [{"kind": "host"}]},
                {"device_id": "peer", "candidates": [{"kind": "relay"}]}
            ]
        });
        assert!(peer_is_relay_only(&relay_only, my_id));

        let mixed = json!({
            "candidate_sets": [
                {"device_id": "peer", "candidates": [{"kind": "host"}, {"kind": "relay"}]}
            ]
        });
        assert!(!peer_is_relay_only(&mixed, my_id));

        let direct_only = json!({
            "candidate_sets": [
                {"device_id": "peer", "candidates": [{"kind": "srflx"}]}
            ]
        });
        assert!(!peer_is_relay_only(&direct_only, my_id));

        let empty = json!({
            "candidate_sets": [
                {"device_id": "peer", "candidates": []}
            ]
        });
        assert!(!peer_is_relay_only(&empty, my_id));

        let self_only = json!({
            "candidate_sets": [
                {"device_id": "me", "candidates": [{"kind": "relay"}]}
            ]
        });
        assert!(!peer_is_relay_only(&self_only, my_id));
    }

    #[test]
    fn relay_fallback_requires_peer_candidates_and_respects_single_retry() {
        let now = Instant::now();
        let make = |eligible: bool, seen: bool, fallback: bool| Attempt {
            native: CancelHandle::new(),
            worker: session::TransportCancel::from(CancelHandle::new()),
            total_deadline: now + TOTAL_CONNECT_BUDGET,
            sponsored_until: None,
            direct_retry_relay_eligible: eligible,
            peer_candidates_seen: seen,
            relay_fallback: fallback,
        };
        assert!(!can_same_account_relay_fallback(
            &make(true, false, false),
            "timeout"
        ));
        assert!(can_same_account_relay_fallback(
            &make(true, true, false),
            "timeout"
        ));
        assert!(can_same_account_relay_fallback(
            &make(true, true, false),
            "punch_timeout"
        ));
        assert!(!can_same_account_relay_fallback(
            &make(true, true, true),
            "timeout"
        ));
        assert!(!can_same_account_relay_fallback(
            &make(false, true, false),
            "timeout"
        ));
        assert!(!can_same_account_relay_fallback(
            &make(true, true, false),
            "permission_denied"
        ));

        let total = now + Duration::from_secs(10);
        assert_eq!(
            capped_deadline(now, total, SAME_ACCOUNT_CANDIDATE_WAIT),
            total
        );
        let room = now + TOTAL_CONNECT_BUDGET;
        assert_eq!(
            capped_deadline(now, room, SAME_ACCOUNT_CANDIDATE_WAIT),
            now + SAME_ACCOUNT_CANDIDATE_WAIT
        );
    }

    #[test]
    fn peer_has_candidates_ignores_self_and_empty_sets() {
        assert!(!peer_has_candidates(&json!({"candidate_sets": []}), "me"));
        assert!(!peer_has_candidates(
            &json!({"candidate_sets": [{"device_id": "me", "candidates": [{"kind": "host"}]}]}),
            "me"
        ));
        assert!(!peer_has_candidates(
            &json!({"candidate_sets": [{"device_id": "peer", "candidates": []}]}),
            "me"
        ));
        assert!(peer_has_candidates(
            &json!({"candidate_sets": [{"device_id": "peer", "candidates": [{"kind": "host"}]}]}),
            "me"
        ));
    }
}
