// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    transport::{ReferenceSlot, Selection},
    AuthenticatedSessionRef, SessionGrant,
};
use crate::{
    media::{MediaManager, TransportSlot},
    media_connection, session, Error, Result,
};
use serde_json::{json, Value};
use std::{
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc,
    },
    time::Duration,
};

// 此分支只有诊断会话进入session::serve；媒体控制流与DATAGRAM只交manager和平台。
#[allow(clippy::too_many_arguments)]
pub(super) fn serve(
    direct: ornova::DirectSession,
    authorization: super::lease_state::SessionAuthorization,
    selection: &Selection,
    cancel: Arc<AtomicBool>,
    commands: mpsc::Receiver<session::Command>,
    snapshot: &session::Snapshot,
    slot: &ReferenceSlot,
    manager: Option<&MediaManager>,
    media_slot: &TransportSlot,
    reply: &mpsc::SyncSender<Result<Value>>,
    relay: Option<&super::relay::Lifetime>,
) -> Result<()> {
    let profile = &selection.profile;
    let expires_at = authorization.expires_at;
    let reference = AuthenticatedSessionRef {
        profile: Arc::downgrade(profile),
        epoch: profile.epoch.clone(),
        cancelled: cancel.clone(),
        session_id: direct.session_id(),
        peer_device_id: direct.peer_device_id(),
        peer_public_key: direct.peer_public_key(),
        route_id: selection.route_id.clone(),
        authorization: Arc::new(std::sync::Mutex::new(authorization)),
        grant: selection.grant,
    };
    reference.validate()?;
    {
        // 与邮箱store_session串行，消除最后一次GET与安装引用之间的终态竞争。
        let mut active = profile.active_reference.lock().map_err(|_| Error::io())?;
        let cached = profile
            .state
            .lock()
            .map_err(|_| Error::io())?
            .sessions
            .get(reference.session_id())
            .cloned();
        if let Some(value) = cached {
            reference.apply(profile, &value)?;
        }
        reference.validate()?;
        *active = Some(reference.clone());
    }
    if direct.is_relay() != relay.is_some() {
        return Err(Error::new("invalid_state", "实际QUIC线路与中继owner不匹配"));
    }
    if let Some(relay) = relay {
        relay.watch(reference.clone())?;
    }
    let mut value = session::connected(&direct);
    value["route_id"] = json!(selection.route_id);
    value["source"] = json!(profile.source_kind);
    value["path"] = json!(if selection.tailcat.is_some(){"tailcat"}else if direct.is_relay() {
        "relay-quic"
    } else {
        "direct-quic"
    });
    value["relay"] = json!(direct.is_relay());
    value["rtt_ms"] = json!(direct.rtt().as_secs_f64() * 1000.0);
    value["rtt_source"] = json!("quic");
    value["server_instance_id"] = json!(profile.instance);
    value["profile_id"] = json!(profile.source.profile_id);
    value["control_session_id"] = json!(reference.session_id());
    value["grant"] = json!(selection.grant);
    value["expires_at"] = json!(expires_at);
    let native_cancel = direct.cancel_handle();
    *profile.transport.lock().map_err(|_| Error::io())? =
        Some((cancel.clone(), native_cancel.clone()));
    match selection.grant {
        SessionGrant::MediaSession => {
            let manager = manager.ok_or_else(|| Error::new("unsupported", "媒体管理器未装配"))?;
            let lease = media_connection::install(
                direct,
                &reference,
                !selection.is_host,
                manager,
                media_slot,
            )?;
            if let Err(error) = reference.validate() {
                manager.revoke_session(reference.session_id());
                media_connection::clear(media_slot, reference.route_id());
                return Err(error);
            }
            if let Err(error) = super::renewal::spawn(
                profile.clone(),
                reference.clone(),
                lease.clone(),
                snapshot.clone(),
                selection.owner.clone(),
            ) {
                reference.revoke();
                native_cancel.cancel();
                manager.revoke_session(reference.session_id());
                media_connection::clear(media_slot, reference.route_id());
                return Err(error);
            }
            value["status"] = json!("media_authorized");
            value["media_ready"] = json!(false);
            value["role"] = json!(if !selection.is_host {
                "client"
            } else {
                "host"
            });
            value["generation"] = json!(lease.descriptor().generation);
            *slot.lock().map_err(|_| Error::io())? = Some(reference.clone());
            profile.established.store(true, Ordering::Release);
            session::publish(snapshot, value.clone());
            let _ = reply.send(Ok(value));
            while reference.validate().is_ok() && lease.validate().is_ok() {
                // 不接收任何诊断数据或媒体字节。
                std::thread::sleep(Duration::from_millis(25));
            }
            if let Err(error) = reference.validate() {
                eprintln!("媒体会话结束: 引用失效 {}", error.code);
            } else if let Err(error) = lease.validate() {
                eprintln!("媒体会话结束: 租约失效 {error:?}");
            }
            reference.revoke();
            native_cancel.cancel();
            manager.revoke_session(reference.session_id());
            media_connection::clear(media_slot, reference.route_id());
        }
        SessionGrant::DiagnosticEcho => {
            let watching = reference.clone();
            let watch_cancel = cancel.clone();
            let watcher = std::thread::Builder::new()
                .name("oreach-session-expiry".into())
                .spawn(move || {
                    while watching.validate().is_ok() {
                        std::thread::sleep(Duration::from_millis(50));
                    }
                    watch_cancel.store(true, Ordering::Release);
                    native_cancel.cancel();
                })
                .map_err(|_| Error::io())?;
            *slot.lock().map_err(|_| Error::io())? = Some(reference);
            profile.established.store(true, Ordering::Release);
            session::publish(snapshot, value.clone());
            let _ = reply.send(Ok(value));
            super::transport::serve_diagnostic(direct, commands, cancel.clone(), snapshot.clone());
            cancel.store(true, Ordering::Release);
            let _ = watcher.join();
        }
    }
    Ok(())
}
