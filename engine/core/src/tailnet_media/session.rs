// SPDX-License-Identifier: AGPL-3.0-only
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
    lease: Option<std::sync::Weak<SessionLease>>,
    taken: bool,
    error: Option<String>,
}
pub(crate) struct Session {
    pub context: Context,
    pub identity: Identity,
    pub channel: Arc<Channel>,
    pub role: MediaRole,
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
    ) -> Arc<Self> {
        let now = Instant::now();
        Arc::new(Self {
            context,
            identity,
            channel,
            role,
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
                lease: None,
                taken: false,
                error: None,
            }),
        })
    }
    pub(crate) fn phase(&self) -> Phase {
        self.state.lock().unwrap().phase
    }
    pub(crate) fn check(&self) -> Result<()> {
        let now = Instant::now();
        let state = self.state.lock().unwrap();
        // 拒绝帧由批准线程唯一发送；查询或身份复核不能抢先关闭连接。
        if state.phase == Phase::Rejected {
            return Err(Error::new("authorization_denied", "本机拒绝媒体申请"));
        }
        let valid = !state.phase.terminal()
            && now < state.deadline
            && now < state.maximum
            && (state.phase != Phase::Active
                || (now.duration_since(state.acknowledged_at) < Duration::from_secs(LIVE_SECONDS)
                    && now.duration_since(state.identity_checked) < Duration::from_secs(3)));
        drop(state);
        if !valid {
            self.terminate(Phase::Expired);
            return Err(Error::new("unauthorized", "Tailnet媒体批准已失效"));
        }
        if self.channel.stopped() {
            // pending会话没有可保留的媒体通道，对端先判过期关闭控制连接时按过期收敛。
            let phase = if self.phase() == Phase::Pending {
                Phase::Expired
            } else {
                Phase::Closed
            };
            self.terminate(phase);
            let code = if phase == Phase::Expired {
                "authorization_expired"
            } else {
                "transport_closed"
            };
            return Err(Error::new(code, "Tailnet控制连接已关闭"));
        }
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
        Ok(())
    }
    pub(crate) fn terminate(&self, phase: Phase) {
        {
            let mut state = self.state.lock().unwrap();
            if !state.phase.terminal() {
                state.phase = phase;
                state.revision += 1;
                state.error.get_or_insert_with(|| {
                    match phase {
                        Phase::Rejected => "authorization_denied",
                        Phase::Cancelled => "cancelled",
                        Phase::Expired => "authorization_expired",
                        _ => "transport_closed",
                    }
                    .into()
                });
            }
        }
        self.channel.cancel();
    }
    pub(crate) fn fail(&self, error: &Error) {
        self.state
            .lock()
            .unwrap()
            .error
            .get_or_insert_with(|| error.code.clone());
        self.terminate(Phase::Closed);
    }
    pub(crate) fn refresh_identity(&self) -> Result<()> {
        self.check()?;
        if let Err(e) = self.identity.refresh() {
            self.fail(&e);
            return Err(e);
        }
        self.check()?;
        self.state.lock().unwrap().identity_checked = Instant::now();
        Ok(())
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
            self.terminate(Phase::Closed);
            return Err(Error::new("stale_generation", "媒体保活会话或序号不符"));
        }
        s.received = h.sequence;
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
