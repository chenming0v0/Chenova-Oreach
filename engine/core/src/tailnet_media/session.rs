// SPDX-License-Identifier: AGPL-3.0-only
mod health;
mod terminal;
use super::{identity::Identity, protocol::*, wire::Channel};
use crate::{Error, Result};
use oreach_media_api::*;
use serde::Serialize;
use serde_json::{json, Value};
use std::{
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

#[derive(Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Phase {
    Pending,
    Accepted,
    Active,
    Rejected,
    Cancelled,
    Expired,
    Closed,
}
impl Phase {
    pub(crate) fn terminal(self) -> bool {
        matches!(
            self,
            Self::Rejected | Self::Cancelled | Self::Expired | Self::Closed
        )
    }
}
struct State {
    phase: Phase,
    revision: u64,
    deadline: Instant,
    maximum: Instant,
    sent: u64,
    received: u64,
    acknowledged: u64,
    acknowledged_at: Instant,
    identity_checked: Instant,
    last_heartbeat: Instant,
    identity_timeouts: u64,
    video: oreach_media_transport::TailnetVideoCounters,
    final_video: Option<Value>,
    ended_at: Option<Instant>,
    end_reason: Option<&'static str>,
    lease: Option<std::sync::Weak<SessionLease>>,
    taken: bool,
    error: Option<String>,
}
pub(crate) struct Session {
    pub context: Context,
    pub identity: Identity,
    pub channel: Arc<Channel>,
    pub role: MediaRole,
    pub profile: StreamControlProfile,
    pub route_id: String,
    state: Mutex<State>,
}
impl Session {
    pub(crate) fn new(
        context: Context,
        identity: Identity,
        channel: Arc<Channel>,
        role: MediaRole,
        route_id: String,
        profile: StreamControlProfile,
    ) -> Arc<Self> {
        let now = Instant::now();
        Arc::new(Self {
            context,
            identity,
            channel,
            role,
            profile,
            route_id,
            state: Mutex::new(State {
                phase: Phase::Pending,
                revision: 1,
                deadline: now + Duration::from_secs(APPROVAL_SECONDS),
                maximum: now + Duration::from_secs(MAX_SECONDS),
                sent: 0,
                received: 0,
                acknowledged: 0,
                acknowledged_at: now,
                identity_checked: now,
                last_heartbeat: now,
                identity_timeouts: 0,
                video: Default::default(),
                final_video: None,
                ended_at: None,
                end_reason: None,
                lease: None,
                taken: false,
                error: None,
            }),
        })
    }
    pub(super) fn video_counters(&self) -> oreach_media_transport::TailnetVideoCounters {
        self.state.lock().unwrap().video.clone()
    }
    pub(crate) fn phase(&self) -> Phase {
        self.state.lock().unwrap().phase
    }
    pub(crate) fn check(&self) -> Result<()> {
        let mut state = self.state.lock().unwrap();
        let now = Instant::now();
        // 拒绝帧由批准线程唯一发送；查询或身份复核不能抢先关闭连接。
        if state.phase == Phase::Rejected {
            return Err(Error::new("authorization_denied", "本机拒绝媒体申请"));
        }
        let expired = state.expiration_reason(now);
        if state.phase.terminal() || expired.is_some() {
            if let Some(reason) = expired {
                state.end_reason.get_or_insert(reason);
                state.terminate(Phase::Expired, None);
            }
            let error = Error::new(
                state.error.as_deref().unwrap_or("unauthorized"),
                "Tailnet媒体批准已失效",
            );
            drop(state);
            self.channel.cancel();
            return Err(error);
        }
        if self.channel.stopped() {
            state.fail(&Error::new("transport_closed", "Tailnet控制连接已关闭"));
            let error = Error::new(
                state.error.as_deref().unwrap_or("transport_closed"),
                "Tailnet控制连接已关闭",
            );
            drop(state);
            self.channel.cancel();
            return Err(error);
        }
        drop(state);
        if let Err(error) = self.identity.check_generation() {
            self.fail(&error);
            return Err(error);
        }
        Ok(())
    }
    pub(crate) fn decide(&self, revision: u64, peer: &str, accepted: bool) -> Result<()> {
        self.check()?;
        let mut state = self.state.lock().unwrap();
        if self.role != MediaRole::Host || peer != self.identity.peer_id {
            return Err(Error::new("permission_denied", "批准peer或角色不符"));
        }
        if matches!(state.phase, Phase::Accepted | Phase::Active) && accepted && revision == 1 {
            return Ok(());
        }
        if state.phase != Phase::Pending || state.revision != revision {
            return Err(Error::new("stale_generation", "媒体申请版本已变化"));
        }
        state.phase = if accepted {
            Phase::Accepted
        } else {
            Phase::Rejected
        };
        state.revision += 1;
        if !accepted {
            state.error = Some("authorization_denied".into());
        }
        // 拒绝响应由批准线程发送；此会话不能重新批准。
        Ok(())
    }
    pub(crate) fn activate(&self) -> Result<()> {
        self.check()?;
        let mut state = self.state.lock().unwrap();
        if !matches!(state.phase, Phase::Pending | Phase::Accepted) {
            return Err(Error::new("invalid_state", "批准状态不可激活"));
        }
        if self.role == MediaRole::Host && state.phase != Phase::Accepted {
            return Err(Error::new("permission_denied", "host尚未明确同意"));
        }
        let now = Instant::now();
        state.phase = Phase::Active;
        state.revision += 1;
        state.deadline = now + Duration::from_secs(LIVE_SECONDS);
        state.acknowledged_at = now;
        state.identity_checked = now;
        state.last_heartbeat = now;
        Ok(())
    }
    pub(crate) fn terminate(&self, phase: Phase) {
        self.state.lock().unwrap().terminate(phase, None);
        self.channel.cancel();
    }
    pub(crate) fn fail(&self, error: &Error) {
        self.state.lock().unwrap().fail(error);
        self.channel.cancel();
    }
    pub(crate) fn fail_at(&self, error: &Error, reason: &'static str) {
        let mut state = self.state.lock().unwrap();
        if !state.phase.terminal() {
            state.end_reason = Some(reason);
            state.fail(error);
        }
        drop(state);
        self.channel.cancel();
    }
    pub(crate) fn refresh_identity(&self) -> Result<()> {
        self.check()?;
        let result = self.identity.refresh();
        let result = self
            .state
            .lock()
            .unwrap()
            .apply_identity_result(result, Instant::now());
        if result.is_err() {
            self.channel.cancel();
        }
        result?;
        self.check()
    }
    pub(crate) fn heartbeat(&self) -> Result<Heartbeat> {
        self.check()?;
        let mut s = self.state.lock().unwrap();
        if s.phase != Phase::Active {
            return Err(Error::new("invalid_state", "媒体尚未授权"));
        }
        s.sent += 1;
        Ok(Heartbeat {
            tailnet_lease: SchemaVersion,
            context: self.context.clone(),
            sequence: s.sent,
            acknowledged: s.received,
        })
    }
    pub(crate) fn receive_heartbeat(&self, h: Heartbeat) -> Result<()> {
        self.check()?;
        let mut s = self.state.lock().unwrap();
        if s.phase != Phase::Active
            || h.context != self.context
            || h.sequence != s.received + 1
            || h.acknowledged > s.sent
            || h.acknowledged < s.acknowledged
        {
            drop(s);
            let error = Error::new("stale_generation", "媒体保活会话或序号不符");
            self.fail_at(&error, "heartbeat_invalid");
            return Err(error);
        }
        s.received = h.sequence;
        s.last_heartbeat = Instant::now();
        s.deadline = (Instant::now() + Duration::from_secs(LIVE_SECONDS)).min(s.maximum);
        if h.acknowledged > s.acknowledged {
            s.acknowledged = h.acknowledged;
            s.acknowledged_at = Instant::now();
        }
        Ok(())
    }
    pub(crate) fn descriptor(&self) -> LeaseDescriptor {
        LeaseDescriptor {
            id: self.context.session_id.clone(),
            peer_device_id: self.identity.peer_id.clone(),
            generation: self.context.generation,
        }
    }
    pub(crate) fn install_lease(&self, lease: Arc<SessionLease>) -> Result<()> {
        self.check()?;
        let mut s = self.state.lock().unwrap();
        if s.phase != Phase::Active || s.lease.is_some() {
            return Err(Error::new("invalid_state", "媒体授权已经登记"));
        }
        s.lease = Some(Arc::downgrade(&lease));
        Ok(())
    }
    pub(crate) fn take(self: &Arc<Self>) -> Result<super::TailnetMediaOwner> {
        self.refresh_identity()?;
        let mut s = self.state.lock().unwrap();
        if s.phase != Phase::Active || s.taken {
            return Err(Error::new("invalid_state", "媒体尚未就绪或已经交接"));
        }
        let lease = s
            .lease
            .as_ref()
            .and_then(std::sync::Weak::upgrade)
            .ok_or_else(|| Error::new("invalid_state", "媒体管理器尚未就绪"))?;
        s.taken = true;
        Ok(super::TailnetMediaOwner {
            session: self.clone(),
            lease,
        })
    }
    pub(crate) fn view(&self) -> Value {
        if !self.phase().terminal() {
            let _ = self.check();
        }
        let s = self.state.lock().unwrap();
        let ttl = s
            .deadline
            .min(s.maximum)
            .saturating_duration_since(Instant::now())
            .as_secs();
        let mut view = json!({"protocol":"oreach-tailnet-media/1", "source":"tailscale", "grant":"media_session",
            "status": if s.phase.terminal() { "media_terminated" } else if s.phase == Phase::Active && s.lease.as_ref().and_then(std::sync::Weak::upgrade).is_some() { "media_authorized" } else { "media_pending" },
            "state":s.phase,"revision":s.revision,"session_id":self.context.session_id,"route_id":self.route_id,
            "peer_id":self.identity.peer_id,"peer_name":self.identity.peer_name,"peer_device_id":self.identity.peer_id,
            "role":self.role,"generation":self.context.generation,"local_generation":self.identity.generation,
            "current_node":self.identity.runtime.epoch,"local_ip":self.identity.local_ip,"peer_ip":self.identity.peer_ip,
            "expires_at":crate::control_plane::now().unwrap_or(0)+ttl,"media_ready":false,"transport":"tailscale"});
        if let Some(error) = &s.error {
            view["error"] = json!(error);
        }
        view["diagnostics"] = s.diagnostics(Instant::now());
        view
    }
}
impl Cancellation for Session {
    fn cancel(&self) {
        self.terminate(Phase::Cancelled);
    }
    fn is_cancelled(&self) -> bool {
        self.check().is_err()
    }
}
impl LeaseGuard for Session {
    fn validate(&self, descriptor: &LeaseDescriptor) -> MediaResult<()> {
        if self.check().is_err()
            || self.phase() != Phase::Active
            || descriptor != &self.descriptor()
        {
            return Err(media_error(Error::new(
                "unauthorized",
                "Tailnet媒体租约失效",
            )));
        }
        Ok(())
    }
}
pub(crate) fn media_error(e: Error) -> MediaError {
    MediaError {
        code: match e.code.as_str() {
            "timeout" => MediaErrorCode::Timeout,
            "cancelled" | "canceled" => MediaErrorCode::Cancelled,
            "unauthorized" | "identity_changed" => MediaErrorCode::Unauthorized,
            _ => MediaErrorCode::TransportClosed,
        },
        stage: MediaStage::Authorization,
        detail: e.message,
        retryable: false,
        upstream_code: None,
    }
}
