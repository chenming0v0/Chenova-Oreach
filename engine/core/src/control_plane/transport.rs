// SPDX-License-Identifier: AGPL-3.0-only
use super::{material, now, number, text, AuthenticatedSessionRef, Profile};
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
    pub target_device_id: String,
    pub expected_key: [u8; 32],
    pub route_id: String,
    pub session_id: Option<String>,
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
            let outcome = establish(&identity, &selection, &signal, &transport_signal, &snapshot);
            match outcome {
                Ok((transport, expires_at))
                    if !signal.load(Ordering::Acquire) && p.check().is_ok() =>
                {
                    p.established.store(true, Ordering::Release);
                    let mut value = session::connected(&transport);
                    value["route_id"] = json!(selection.route_id);
                    value["source"] = json!(p.source_kind);
                    value["path"] = json!("direct-quic");
                    value["profile_id"] = json!(p.source.profile_id);
                    let authenticated = AuthenticatedSessionRef {
                        profile: Arc::downgrade(&p),
                        cancelled: signal.clone(),
                        session_id: transport.session_id(),
                        peer_device_id: transport.peer_device_id(),
                        peer_public_key: transport.peer_public_key(),
                        route_id: selection.route_id.clone(),
                        expires_at,
                    };
                    *reference.lock().unwrap_or_else(|e| e.into_inner()) = Some(authenticated);
                    session::publish(&snapshot, value.clone());
                    let _ = reply.send(Ok(value));
                    let watch_p = p.clone();
                    let watch_cancel = signal.clone();
                    let watch_transport = transport.cancel_handle();
                    // 此监视器只处理撤销/期限，不读取 DirectSession。
                    let watcher = std::thread::Builder::new()
                        .name("oreach-session-expiry".into())
                        .spawn(move || {
                            while !watch_cancel.load(Ordering::Acquire)
                                && watch_p.check().is_ok()
                                && now().unwrap_or(u64::MAX) < expires_at
                            {
                                std::thread::sleep(Duration::from_millis(50));
                            }
                            watch_cancel.store(true, Ordering::Release);
                            watch_transport.cancel();
                        });
                    if watcher.is_err() {
                        signal.store(true, Ordering::Release);
                        transport_signal.cancel();
                    }
                    session::serve(transport, receiver, signal.clone(), snapshot.clone());
                    signal.store(true, Ordering::Release);
                    transport_signal.cancel();
                    if let Ok(w) = watcher {
                        let _ = w.join();
                    }
                }
                Ok(_) => {
                    let _ = reply.send(Err(Error::new("cancelled", "连接已取消")));
                }
                Err(e) => {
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
                        let _ = close_p.close_session(&id, "user_cancelled");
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
fn establish(
    identity: &Identity,
    s: &Selection,
    cancel: &Arc<AtomicBool>,
    transport_cancel: &CancelHandle,
    snapshot: &session::Snapshot,
) -> Result<(DirectSession, u64)> {
    let p = &s.profile;
    let target = s.session_id.is_some();
    // 选线后的账号失效不得继续使用尚有效的设备token建立新会话。
    let account = p.source.request(
        "GET",
        "/v0/account",
        Some(&p.account_token),
        None,
        None,
        cancel,
        None,
    )?;
    if account["account_id"] != p.account["account_id"] {
        return Err(Error::new("unauthorized", "线路账号已变化"));
    }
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
    let mut value = if let Some(id) = &s.session_id {
        p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?
    } else {
        p.create(&s.target_device_id, super::random_id()?, cancel)?
    };
    let id = text(&value, "session_id")?.to_owned();
    *p.active_session.lock().map_err(|_| Error::io())? = Some(id.clone());
    if target {
        let approved = p.approved.lock().map_err(|_| Error::io())?.remove(&id);
        if approved.as_deref() != Some(text(&value["initiator"]["identity_key"], "public_key")?) {
            return Err(Error::new("permission_denied", "没有本机明确批准的会话"));
        }
    }
    session::publish(
        snapshot,
        json!({"status":"awaiting_approval","control_session_id":id,"route_id":s.route_id,"profile_id":p.source.profile_id}),
    );
    let deadline = Instant::now() + Duration::from_secs(80);
    loop {
        material::validate(&value, identity, target, &s.expected_key)?;
        if value["state"] == "accepted" {
            break;
        }
        if Instant::now() >= deadline {
            return Err(Error::timeout());
        }
        pause(cancel, p, Duration::from_secs(4))?;
        value = p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?;
    }
    let (socket, addr) = material::socket(&s.bind_addr, s.advertise_addr.as_deref())?;
    let candidates =
        super::candidates::gather(p, &socket, addr, number(&value, "expires_at")?, cancel)?;
    let body = json!({"candidate_generation":1,"candidates":candidates,"transport_identity":identity.transport_identity().map_err(oreach_mini_backend::failure)?});
    let receipt = p.mutation(
        "PUT",
        &format!("/v0/sessions/{id}/candidates"),
        body,
        None,
        cancel,
    )?;
    if receipt["session_id"] != id || receipt["candidate_generation"] != 1 {
        return Err(Error::new("invalid_response", "候选发布回执不匹配"));
    }
    let material = loop {
        p.check()?;
        value = p.api_cancel("GET", &format!("/v0/sessions/{id}"), None, None, cancel)?;
        material::validate(&value, identity, target, &s.expected_key)?;
        if let Some(material) = material::materials(&value)? {
            break material;
        }
        if Instant::now() >= deadline {
            return Err(Error::timeout());
        }
        pause(cancel, p, Duration::from_secs(4))?;
    };
    if cancel.load(Ordering::Acquire) {
        return Err(Error::new("cancelled", "连接已取消"));
    }
    super::wipe_json(&mut value);
    let budget = Duration::from_secs(material.approved.expires_at.saturating_sub(now()?).min(8));
    if budget.is_zero() {
        return Err(Error::new("session_expired", "候选或准入已过期"));
    }
    session::publish(
        snapshot,
        json!({"status":"connecting","route_id":s.route_id,"control_session_id":id,"profile_id":p.source.profile_id}),
    );
    let session = if target {
        let mut listener = p.registry.listener(
            identity.clone(),
            socket,
            &material.approved,
            material.initiator_key,
            &material.initiator_transport,
            material.initiator_candidates,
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
                    continue
                }
                Err(_) => return Err(Error::new("authorization_denied", "协调握手失败")),
            }
        }
    } else {
        p.registry.claim(material.approved.context_id)?;
        coordination::connect(
            identity.clone(),
            socket,
            &material.approved,
            s.expected_key,
            budget,
            transport_cancel.clone(),
        )?
    };
    if session.session_id() != id {
        return Err(Error::new("authorization_denied", "TLS会话授权ID不匹配"));
    }
    if session.peer_public_key() != s.expected_key {
        return Err(Error::new("identity_changed", "TLS认证身份与选线不一致"));
    }
    Ok((session, material.expires_at))
}
