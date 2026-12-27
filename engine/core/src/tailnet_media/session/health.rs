// SPDX-License-Identifier: AGPL-3.0-only
use super::{Phase, State, LIVE_SECONDS};
use crate::{Error, Result};
use serde_json::{json, Value};
use std::time::{Duration, Instant};

const IDENTITY_VALIDITY: Duration = Duration::from_secs(3);

impl State {
    pub(super) fn expiration_reason(&self, now: Instant) -> Option<&'static str> {
        if self.phase.terminal() {
            None
        } else if now >= self.maximum {
            Some("session_maximum_reached")
        } else if now >= self.deadline {
            Some(if self.phase == Phase::Active {
                "heartbeat_receive_timeout"
            } else {
                "approval_timeout"
            })
        } else if self.phase == Phase::Active
            && now.duration_since(self.acknowledged_at) >= Duration::from_secs(LIVE_SECONDS)
        {
            Some("heartbeat_ack_timeout")
        } else if self.phase == Phase::Active
            && now.duration_since(self.identity_checked) >= IDENTITY_VALIDITY
        {
            Some("identity_refresh_timeout")
        } else {
            None
        }
    }

    pub(super) fn apply_identity_result(&mut self, result: Result<()>, now: Instant) -> Result<()> {
        if self.phase.terminal() {
            return Err(Error::new(
                self.error.as_deref().unwrap_or("unauthorized"),
                "Tailnet会话已终止",
            ));
        }
        if let Err(error) = result {
            if error.code == "timeout" {
                self.identity_timeouts += 1;
                // 查询超时不等于身份撤销；仅在上次成功复核的原有有效期内重试，不续期。
                if self.phase == Phase::Active && self.expiration_reason(now).is_none() {
                    return Ok(());
                }
            }
            if let Some(reason) = self.expiration_reason(now) {
                self.end_reason = Some(reason);
                self.terminate(Phase::Expired, None);
            } else {
                self.end_reason = Some("identity_refresh_failed");
                self.fail(&error);
            }
            return Err(error);
        }
        // 迟到的成功结果不能重新激活已过期授权。
        if let Some(reason) = self.expiration_reason(now) {
            self.end_reason = Some(reason);
            self.terminate(Phase::Expired, None);
            return Err(Error::new("unauthorized", "Tailnet媒体批准已失效"));
        }
        self.identity_checked = now;
        Ok(())
    }

    pub(super) fn diagnostics(&self, now: Instant) -> Value {
        // 终态保留触发时的计数和时间差，避免后续清理轮询冲淡现场。
        let now = self.ended_at.unwrap_or(now);
        json!({
            "end_reason": self.end_reason,
            "heartbeat_sent": self.sent,
            "heartbeat_received": self.received,
            "heartbeat_acknowledged": self.acknowledged,
            "last_heartbeat_age_ms": now.saturating_duration_since(self.last_heartbeat).as_millis() as u64,
            "ack_age_ms": now.saturating_duration_since(self.acknowledged_at).as_millis() as u64,
            "identity_age_ms": now.saturating_duration_since(self.identity_checked).as_millis() as u64,
            "identity_timeouts": self.identity_timeouts,
            "video": self.final_video.clone().unwrap_or_else(|| self.video.diagnostics()),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn active(now: Instant) -> State {
        State {
            phase: Phase::Active,
            revision: 3,
            deadline: now + Duration::from_secs(LIVE_SECONDS),
            maximum: now + Duration::from_secs(8 * 3600),
            sent: 2,
            received: 2,
            acknowledged: 1,
            acknowledged_at: now,
            identity_checked: now,
            last_heartbeat: now,
            identity_timeouts: 0,
            video: Default::default(),
            final_video: None,
            ended_at: None,
            end_reason: None,
            lease: None,
            taken: true,
            error: None,
        }
    }

    #[test]
    fn snapshot_timeout_can_recover_inside_existing_identity_budget() {
        let now = Instant::now();
        let mut state = active(now);
        state
            .apply_identity_result(Err(Error::timeout()), now + Duration::from_secs(1))
            .unwrap();
        assert!(state.phase == Phase::Active);
        assert_eq!(state.identity_checked, now);
        assert_eq!(state.identity_timeouts, 1);
        let recovered = now + Duration::from_millis(1500);
        state.apply_identity_result(Ok(()), recovered).unwrap();
        assert_eq!(state.identity_checked, recovered);
        assert!(state.error.is_none());
    }

    #[test]
    fn repeated_timeouts_do_not_extend_authorization() {
        let now = Instant::now();
        let mut state = active(now);
        for second in 1..=2 {
            state
                .apply_identity_result(Err(Error::timeout()), now + Duration::from_secs(second))
                .unwrap();
        }
        assert!(state
            .apply_identity_result(Err(Error::timeout()), now + IDENTITY_VALIDITY)
            .is_err());
        assert!(state.phase == Phase::Expired);
        assert_eq!(state.end_reason, Some("identity_refresh_timeout"));
        assert_eq!(state.identity_checked, now);
    }

    #[test]
    fn late_success_does_not_revive_expired_identity() {
        let now = Instant::now();
        let mut state = active(now);
        assert!(state
            .apply_identity_result(Ok(()), now + IDENTITY_VALIDITY)
            .is_err());
        assert!(state.phase == Phase::Expired);
        assert_eq!(state.identity_checked, now);
    }

    #[test]
    fn explicit_identity_change_and_query_errors_revoke_immediately() {
        for code in [
            "identity_changed",
            "permission_denied",
            "route_unavailable",
            "io",
        ] {
            let now = Instant::now();
            let mut state = active(now);
            assert!(state
                .apply_identity_result(Err(Error::new(code, "复核失败")), now)
                .is_err());
            assert!(state.phase == Phase::Closed);
            assert_eq!(state.error.as_deref(), Some(code));
            assert_eq!(state.end_reason, Some("identity_refresh_failed"));
        }
    }

    #[test]
    fn pending_session_has_no_timeout_grace() {
        let now = Instant::now();
        let mut state = active(now);
        state.phase = Phase::Pending;
        assert!(state
            .apply_identity_result(Err(Error::timeout()), now)
            .is_err());
        assert!(state.phase == Phase::Closed);
    }

    #[test]
    fn healthy_identity_cannot_hide_heartbeat_expiry() {
        let now = Instant::now();
        let mut state = active(now);
        state.deadline = now + Duration::from_secs(60);
        let later = now + Duration::from_secs(LIVE_SECONDS);
        state.identity_checked = later;
        assert_eq!(
            state.expiration_reason(later),
            Some("heartbeat_ack_timeout")
        );
        assert!(state
            .apply_identity_result(Err(Error::timeout()), later)
            .is_err());
        assert!(state.phase == Phase::Expired);
    }

    #[test]
    fn terminal_reason_and_diagnostics_survive_cleanup() {
        let now = Instant::now();
        let mut state = active(now);
        state.end_reason = Some("control_receive_failed");
        state.fail(&Error::new("transport_closed", "连接结束"));
        let original = state.diagnostics(now);
        state.terminate(Phase::Cancelled, None);
        assert!(state.apply_identity_result(Ok(()), now).is_err());
        assert_eq!(state.end_reason, Some("control_receive_failed"));
        assert_eq!(state.diagnostics(now + Duration::from_secs(30)), original);
    }
}
