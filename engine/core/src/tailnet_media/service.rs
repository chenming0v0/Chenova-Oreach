// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    protocol::*,
    session::{Phase, Session},
    wire::{Channel, Reader},
};
use crate::{media::MediaManager, tunnel::Runtime, Error, Result};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex, Weak,
    },
    thread::JoinHandle,
    time::{Duration, Instant},
};

pub(crate) fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
}

struct ResetStopping<'a>(&'a AtomicBool);
impl Drop for ResetStopping<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

pub(crate) struct Entry {
    pub channel: Arc<Channel>,
    pub session: Mutex<Option<Arc<Session>>>,
    pub initial: Mutex<Value>,
}
impl Entry {
    pub fn view(&self) -> Value {
        lock(&self.session)
            .as_ref()
            .map_or_else(|| lock(&self.initial).clone(), |s| s.view())
    }
    pub(super) fn attach(&self, session: Arc<Session>) -> Result<()> {
        // 和 finish 按相同顺序加锁，迟到的 Pending 不得覆盖拨号取消终态。
        let mut slot = lock(&self.session);
        if slot.is_some() || self.channel.stopped() || lock(&self.initial)["state"] != "connecting"
        {
            return Err(Error::new("cancelled", "Tailnet媒体申请已结束"));
        }
        *slot = Some(session);
        Ok(())
    }
    pub fn cancel(&self) {
        self.finish(None);
    }
    pub(super) fn finish(&self, error: Option<&Error>) {
        let slot = lock(&self.session);
        if let Some(session) = slot.as_ref() {
            match error {
                Some(error) => session.fail(error),
                None => session.terminate(Phase::Cancelled),
            }
        } else {
            finish_connecting(&mut lock(&self.initial), error);
        }
        drop(slot);
        self.channel.cancel();
    }
}

fn finish_connecting(initial: &mut Value, error: Option<&Error>) {
    if initial["state"] != "connecting" {
        return;
    }
    initial["status"] = json!("media_terminated");
    if let Some(error) = error {
        initial["state"] = json!("closed");
        initial["error"] = json!(error.code);
    } else {
        initial["state"] = json!("cancelled");
    }
}
fn select_tailnet_ip(local_addresses: &[String]) -> Option<&str> {
    local_addresses
        .iter()
        .find(|ip| ip.parse::<std::net::IpAddr>().is_ok_and(|ip| ip.is_ipv4()))
        .or(local_addresses.first())
        .map(String::as_str)
}

fn listener_matches_ip(local_address: &str, current_ip: Option<&str>) -> bool {
    let Some(current_ip) = current_ip.and_then(|ip| ip.parse::<std::net::IpAddr>().ok()) else {
        return false;
    };
    local_address
        .parse::<std::net::SocketAddr>()
        .ok()
        .is_some_and(|addr| addr.ip() == current_ip)
}

fn listener_status(identity_only: bool, address: Option<String>) -> Value {
    let identity_listening = address.is_some();
    json!({
        "source": "tailscale",
        "listening": !identity_only && identity_listening,
        "identity_listening": identity_listening,
        "address": address,
    })
}

struct ListenerOwner {
    listener: oreach_tunnel::Listener,
    stream_listener: Option<oreach_tunnel::Listener>,
    runtime: Arc<Runtime>,
    generation: u64,
    same_account_only: bool,
    identity_only: bool,
    stopped: Arc<AtomicBool>,
}
#[derive(Default)]
pub(crate) struct Service {
    entries: Mutex<HashMap<String, Arc<Entry>>>,
    channels: Mutex<Vec<Weak<Channel>>>,
    listener: Mutex<Option<ListenerOwner>>,
    jobs: Mutex<Vec<JoinHandle<()>>>,
    gate: Mutex<()>,
    closed: AtomicBool,
    stopping: AtomicBool,
}
impl Service {
    pub(crate) fn channel(&self, runtime: &Runtime) -> Result<Arc<Channel>> {
        if self.closed.load(Ordering::Acquire) || self.stopping.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        let mut channels = lock(&self.channels);
        if self.stopping.load(Ordering::Acquire) {
            return Err(Error::new("busy", "Tailnet媒体正在停止"));
        }
        channels.retain(|s| s.upgrade().is_some_and(|s| !s.stopped()));
        if channels.len() >= 8 {
            return Err(Error::new("busy", "Tailnet媒体申请连接已满"));
        }
        let channel = Channel::new(&runtime.engine)?;
        channels.push(Arc::downgrade(&channel));
        Ok(channel)
    }
    pub(crate) fn insert(&self, id: &str, entry: Arc<Entry>) -> Result<()> {
        let mut entries = lock(&self.entries);
        if self.closed.load(Ordering::Acquire) || self.stopping.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        if entries.contains_key(id) {
            return Err(Error::new(
                "duplicate_request",
                "此会话申请已使用，请重新申请",
            ));
        }
        if entries.values().any(|old| !old.channel.stopped()) {
            return Err(Error::new("busy", "已有Tailnet媒体审批或活动会话"));
        }
        // 保留终态墓碑，禁止旧session重入；到达上限明确重启服务。
        if entries.len() >= 4096 {
            return Err(Error::new("busy", "媒体申请历史已满，请重启引擎"));
        }
        entries.insert(id.into(), entry);
        Ok(())
    }
    pub(crate) fn get(&self, id: &str) -> Result<Arc<Entry>> {
        lock(&self.entries)
            .get(id)
            .cloned()
            .ok_or_else(|| Error::new("not_found", "Tailnet媒体申请不存在"))
    }
    pub(crate) fn spawn(&self, job: impl FnOnce() + Send + 'static) -> Result<()> {
        let mut jobs = lock(&self.jobs);
        let mut i = 0;
        while i < jobs.len() {
            if jobs[i].is_finished() {
                let _ = jobs.swap_remove(i).join();
            } else {
                i += 1;
            }
        }
        if self.closed.load(Ordering::Acquire) || self.stopping.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        jobs.push(
            std::thread::Builder::new()
                .name("oreach-tailnet-media".into())
                .spawn(job)
                .map_err(|_| Error::io())?,
        );
        Ok(())
    }
    pub(crate) fn listen(
        self: &Arc<Self>,
        runtime: Arc<Runtime>,
        port: u16,
        manager: Option<MediaManager>,
        same_account_only: bool,
        identity_only: bool,
    ) -> Result<Value> {
        if !identity_only && manager.is_none() {
            return Err(Error::unavailable());
        }
        let _gate = self
            .gate
            .try_lock()
            .map_err(|_| Error::new("busy", "媒体监听正在启动"))?;
        if self.closed.load(Ordering::Acquire) || self.stopping.load(Ordering::Acquire) {
            return Err(Error::new("busy", "Tailnet媒体正在停止"));
        }
        let generation = runtime.generation.load(Ordering::Acquire);
        let state = runtime.snapshot()?;
        if !state.logged_in {
            return Err(Error::new("unauthorized", "Tailscale尚未登录"));
        }
        let ip = select_tailnet_ip(&state.local_addresses).ok_or_else(Error::unavailable)?;
        let mut slot = lock(&self.listener);
        if let Some(owner) = slot.as_ref() {
            if !owner.stopped.load(Ordering::Acquire)
                && Arc::ptr_eq(&owner.runtime, &runtime)
                && owner.generation == generation
                && owner.same_account_only == same_account_only
                && owner.identity_only == identity_only
                && listener_matches_ip(&owner.listener.local_address, Some(ip))
            {
                return Ok(listener_status(
                    owner.identity_only,
                    Some(owner.listener.local_address.clone()),
                ));
            }
            owner.stopped.store(true, Ordering::Release);
            let _ = owner.listener.close();
            if let Some(value) = &owner.stream_listener {
                let _ = value.close();
            }
        }
        let listener = runtime
            .node
            .listen_tcp(Some(ip), port, 250)
            .map_err(super::wire::error)?;
        let stream_listener = if port == DEFAULT_PORT && !identity_only {
            match runtime
                .node
                .listen_tcp(Some(ip), super::bootstrap::STREAM_PORT, 250)
            {
                Ok(value) => Some(value),
                Err(error) => {
                    let _ = listener.close();
                    return Err(super::wire::error(error));
                }
            }
        } else {
            None
        };
        let address = listener.local_address.clone();
        let stopped = Arc::new(AtomicBool::new(false));
        let service = self.clone();
        let accept = listener.clone();
        let stop = stopped.clone();
        let node = runtime.clone();
        let stream_manager = manager.clone();
        if let Err(e) = self.spawn(move || {
            while !stop.load(Ordering::Acquire)
                && !service.closed.load(Ordering::Acquire)
                && !service.stopping.load(Ordering::Acquire)
                && node.check().is_ok()
                && node.generation.load(Ordering::Acquire) == generation
            {
                match accept.accept(100, None) {
                    Ok(socket) => {
                        let channel = match service.channel(&node) {
                            Ok(c) => c,
                            Err(_) => {
                                let _ = socket.close();
                                continue;
                            }
                        };
                        if channel.install(socket).is_err() || stop.load(Ordering::Acquire) {
                            channel.cancel();
                            continue;
                        }
                        let work = channel.clone();
                        let peer_service = service.clone();
                        let peer_node = node.clone();
                        let peer_manager = manager.clone();
                        if service
                            .spawn(move || {
                                super::handshake::host(
                                    peer_service,
                                    peer_node,
                                    generation,
                                    work,
                                    peer_manager,
                                    oreach_media_api::StreamControlProfile::Legacy,
                                    same_account_only,
                                )
                            })
                            .is_err()
                        {
                            channel.cancel();
                        }
                    }
                    Err(e) if e.code == "timeout" => {}
                    Err(_) => break,
                }
            }
            stop.store(true, Ordering::Release);
            let _ = accept.close();
        }) {
            let _ = listener.close();
            if let Some(value) = &stream_listener {
                let _ = value.close();
            }
            return Err(e);
        }
        if let Some(accept) = stream_listener.clone() {
            let service = self.clone();
            let node = runtime.clone();
            let stop = stopped.clone();
            if let Err(error) = self.spawn(move || {
                while !stop.load(Ordering::Acquire)
                    && !service.stopping.load(Ordering::Acquire)
                    && !service.closed.load(Ordering::Acquire)
                    && node.check().is_ok()
                    && node.generation.load(Ordering::Acquire) == generation
                {
                    match accept.accept(100, None) {
                        Ok(socket) => {
                            let channel = match service.channel(&node) {
                                Ok(value) => value,
                                Err(_) => {
                                    let _ = socket.close();
                                    continue;
                                }
                            };
                            if channel.install(socket).is_err() || stop.load(Ordering::Acquire) {
                                channel.cancel();
                                continue;
                            }
                            let work = channel.clone();
                            let peer_service = service.clone();
                            let peer_node = node.clone();
                            let peer_manager = stream_manager.clone();
                            if service
                                .spawn(move || {
                                    super::handshake::host(
                                        peer_service,
                                        peer_node,
                                        generation,
                                        work,
                                        peer_manager,
                                        oreach_media_api::StreamControlProfile::StreamV2,
                                        same_account_only,
                                    )
                                })
                                .is_err()
                            {
                                channel.cancel();
                            }
                        }
                        Err(e) if e.code == "timeout" => {}
                        Err(_) => break,
                    }
                }
                stop.store(true, Ordering::Release);
                let _ = accept.close();
            }) {
                stopped.store(true, Ordering::Release);
                let _ = listener.close();
                if let Some(value) = &stream_listener {
                    let _ = value.close();
                }
                return Err(error);
            }
        }
        *slot = Some(ListenerOwner {
            listener,
            stream_listener,
            runtime,
            generation,
            same_account_only,
            identity_only,
            stopped,
        });
        Ok(
            json!({"source":"tailscale","listening":!identity_only,"identity_listening":true,"address":address,"protocol":"oreach-tailnet-media/1"}),
        )
    }
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn connect(
        self: &Arc<Self>,
        runtime: Arc<Runtime>,
        generation: u64,
        peer: String,
        port: u16,
        route_id: String,
        manager: MediaManager,
    ) -> Result<Value> {
        let _gate = self
            .gate
            .try_lock()
            .map_err(|_| Error::new("busy", "媒体申请正在创建"))?;
        let entries: Vec<_> = lock(&self.entries).values().cloned().collect();
        if entries.iter().any(|e| !e.channel.stopped()) {
            return Err(Error::new("busy", "请先结束当前Tailnet媒体申请"));
        }
        let id = random_id()?;
        let channel = self.channel(&runtime)?;
        let entry = Arc::new(Entry {
            channel: channel.clone(),
            session: Mutex::new(None),
            initial: Mutex::new(
                json!({"status":"media_pending","state":"connecting","source":"tailscale","grant":"media_session","session_id":id,"route_id":route_id,"peer_id":peer,"role":"client","media_ready":false}),
            ),
        });
        self.insert(&id, entry.clone())?;
        let result = entry.view();
        let service = self.clone();
        let fallback = entry.clone();
        if let Err(e) = self.spawn(move || {
            super::handshake::client(
                service, runtime, generation, peer, port, route_id, id, entry, manager,
            )
        }) {
            fallback.cancel();
            return Err(e);
        }
        Ok(result)
    }
    pub(crate) fn take(&self, route_id: &str) -> Result<super::TailnetMediaOwner> {
        let entries: Vec<_> = lock(&self.entries).values().cloned().collect();
        for entry in entries {
            let session = lock(&entry.session).clone();
            if let Some(session) = session.filter(|s| s.route_id == route_id) {
                return session.take();
            }
        }
        Err(Error::new("permission_denied", "此线路没有Tailnet媒体批准"))
    }
    pub(crate) fn list(&self) -> Value {
        let entries: Vec<_> = lock(&self.entries).values().cloned().collect();
        let candidate = {
            let owner = lock(&self.listener);
            owner
                .as_ref()
                .filter(|owner| {
                    !self.closed.load(Ordering::Acquire)
                        && !self.stopping.load(Ordering::Acquire)
                        && !owner.stopped.load(Ordering::Acquire)
                        && owner.runtime.generation.load(Ordering::Acquire) == owner.generation
                })
                .map(|owner| {
                    (
                        owner.listener.local_address.clone(),
                        owner.runtime.clone(),
                        owner.identity_only,
                    )
                })
        };
        let (identity_only, address) = match candidate {
            Some((local_address, runtime, identity_only)) => {
                let active = runtime.snapshot().ok().is_some_and(|state| {
                    state.logged_in
                        && listener_matches_ip(
                            &local_address,
                            select_tailnet_ip(&state.local_addresses),
                        )
                });
                (identity_only, active.then_some(local_address))
            }
            None => (false, None),
        };
        let mut view = listener_status(identity_only, address);
        view["sessions"] = json!(entries.iter().map(|e| e.view()).collect::<Vec<_>>());
        view
    }
    pub(crate) fn cancel_all(&self) {
        let entries: Vec<_> = lock(&self.entries).values().cloned().collect();
        for entry in entries {
            entry.cancel();
        }
        let channels: Vec<_> = lock(&self.channels)
            .iter()
            .filter_map(Weak::upgrade)
            .collect();
        for channel in channels {
            channel.cancel();
        }
    }
    pub(crate) fn stop(&self, close: bool) -> Result<()> {
        self.stopping.store(true, Ordering::Release);
        let _reset = ResetStopping(&self.stopping);
        self.cancel_all();
        if close {
            self.closed.store(true, Ordering::Release);
        }
        let _gate = self
            .gate
            .try_lock()
            .map_err(|_| Error::new("busy", "Tailnet媒体操作尚未退出，保留所有者"))?;
        if let Some(owner) = lock(&self.listener).as_ref() {
            owner.stopped.store(true, Ordering::Release);
            let _ = owner.listener.close();
            if let Some(value) = &owner.stream_listener {
                let _ = value.close();
            }
        }
        self.cancel_all();
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            {
                let mut jobs = lock(&self.jobs);
                let mut i = 0;
                while i < jobs.len() {
                    if jobs[i].is_finished() {
                        let _ = jobs.swap_remove(i).join();
                    } else {
                        i += 1;
                    }
                }
                if jobs.is_empty() {
                    drop(jobs);
                    lock(&self.listener).take();
                    return Ok(());
                }
            }
            if Instant::now() >= deadline {
                return Err(Error::new("busy", "Tailnet媒体线程尚未退出，保留所有者"));
            }
            std::thread::sleep(Duration::from_millis(5));
        }
    }
}
pub(crate) fn maintain(session: Arc<Session>, manager: MediaManager) {
    let mut next_heartbeat = Instant::now();
    let mut next_identity = Instant::now();
    let mut next_diagnostic = Instant::now();
    while session.check().is_ok() {
        if oreach_media_api::session_log::enabled() && Instant::now() >= next_diagnostic {
            let view = session.view();
            oreach_media_api::session_log::record(
                "tailnet",
                "tailnet.health",
                &format!(
                    "role={} revision={} health={}",
                    view["role"], view["revision"], view["diagnostics"]
                ),
                false,
            );
            next_diagnostic = Instant::now() + Duration::from_secs(5);
        }
        if Instant::now() >= next_identity {
            if session.refresh_identity().is_err() {
                break;
            }
            next_identity = Instant::now() + Duration::from_millis(500);
        }
        if Instant::now() >= next_heartbeat {
            if let Err(error) = session.heartbeat().and_then(|h| session.channel.send(&h)) {
                session.fail_at(&error, "heartbeat_send_failed");
                break;
            }
            next_heartbeat = Instant::now() + Duration::from_secs(10);
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    session.terminate(Phase::Closed);
    manager.revoke_session(&session.context.session_id);
}
pub(crate) fn install(
    session: &Arc<Session>,
    reader: Reader,
    manager: &MediaManager,
) -> Result<()> {
    let lease = manager
        .authorize_tailnet(session.clone(), reader)
        .map_err(crate::media::request_error)?;
    if let Err(e) = session.install_lease(lease) {
        manager.revoke_session(&session.context.session_id);
        return Err(e);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn first_connecting_terminal_survives_cleanup_and_late_dial_failure() {
        let mut view = json!({"state":"connecting","status":"media_pending"});
        let mut cancelled = view.clone();
        let error = Error::new("tailnet_service_unreachable", "连接未建立");
        finish_connecting(&mut view, Some(&error));
        finish_connecting(&mut view, None);
        assert_eq!(view["state"], "closed");
        assert_eq!(view["status"], "media_terminated");
        assert_eq!(view["error"], error.code);
        finish_connecting(&mut cancelled, None);
        finish_connecting(&mut cancelled, Some(&error));
        assert_eq!(cancelled["state"], "cancelled");
        assert_eq!(cancelled["status"], "media_terminated");
        assert!(cancelled.get("error").is_none());
    }

    #[test]
    fn listener_ip_matching_detects_stale_ip_changes() {
        let addrs_v4 = vec!["fd7a:115c:a1e0::1".to_string(), "100.64.0.1".to_string()];
        assert_eq!(select_tailnet_ip(&addrs_v4), Some("100.64.0.1"));
        assert!(listener_matches_ip(
            "100.64.0.1:46980",
            select_tailnet_ip(&addrs_v4)
        ));
        assert!(!listener_matches_ip(
            "100.64.0.2:46980",
            select_tailnet_ip(&addrs_v4)
        ));

        let addrs_v6 = vec!["fd7a:115c:a1e0::2".to_string()];
        assert_eq!(select_tailnet_ip(&addrs_v6), Some("fd7a:115c:a1e0::2"));
        assert!(listener_matches_ip(
            "[fd7a:115c:a1e0::2]:46980",
            select_tailnet_ip(&addrs_v6)
        ));
        assert!(!listener_matches_ip(
            "[fd7a:115c:a1e0::1]:46980",
            select_tailnet_ip(&addrs_v6)
        ));

        assert!(!listener_matches_ip("100.64.0.1:46980", None));
        assert!(!listener_matches_ip("invalid", Some("100.64.0.1")));
    }

    #[test]
    fn identity_only_listener_status_does_not_report_media_listening() {
        let identity = listener_status(true, Some("100.64.0.1:46980".into()));
        assert_eq!(identity["listening"], false);
        assert_eq!(identity["identity_listening"], true);
        assert_eq!(identity["address"], "100.64.0.1:46980");

        let full = listener_status(false, Some("100.64.0.1:46980".into()));
        assert_eq!(full["listening"], true);
        assert_eq!(full["identity_listening"], true);

        let stopped = listener_status(true, None);
        assert_eq!(stopped["listening"], false);
        assert_eq!(stopped["identity_listening"], false);
        assert!(stopped["address"].is_null());
    }
}
