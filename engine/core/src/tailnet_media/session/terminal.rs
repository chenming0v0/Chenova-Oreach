// SPDX-License-Identifier: AGPL-3.0-only
use super::{Phase, State};
use crate::Error;

impl State {
    // 调用方持有状态锁，终态、错误和修订必须同时写入。
    pub(super) fn terminate(&mut self, phase: Phase, error: Option<&str>) {
        if self.phase.terminal() {
            return;
        }
        self.phase = phase;
        self.ended_at = Some(std::time::Instant::now());
        self.final_video = Some(self.video.diagnostics());
        self.end_reason.get_or_insert(match phase {
            Phase::Rejected => "authorization_denied",
            Phase::Cancelled => "cancelled",
            Phase::Expired => "authorization_expired",
            _ => "transport_closed",
        });
        self.revision += 1;
        self.error = Some(
            error
                .unwrap_or(match phase {
                    Phase::Rejected => "authorization_denied",
                    Phase::Cancelled => "cancelled",
                    Phase::Expired => "authorization_expired",
                    _ => "transport_closed",
                })
                .into(),
        );
        oreach_media_api::session_log::record(
            "tailnet",
            "tailnet.terminated",
            &format!(
                "state={} revision={} code={} health={}",
                serde_json::to_string(&self.phase).unwrap_or_default(),
                self.revision,
                self.error.as_deref().unwrap_or("none"),
                self.diagnostics(std::time::Instant::now())
            ),
            true,
        );
    }

    pub(super) fn fail(&mut self, error: &Error) {
        // 待批准连接的EOF与主动检查共用失效语义，不能由收包调度决定终态。
        // 已接受/活跃连接仍保留传输错误；明确拒绝和本地取消由终态守卫保留。
        if self.phase == Phase::Pending
            && matches!(
                error.code.as_str(),
                "transport_closed" | "closed" | "cancelled" | "canceled"
            )
        {
            self.terminate(Phase::Expired, None);
        } else {
            self.terminate(Phase::Closed, Some(&error.code));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    fn state(phase: Phase, revision: u64) -> State {
        let now = Instant::now();
        State {
            phase,
            revision,
            deadline: now + Duration::from_secs(60),
            maximum: now + Duration::from_secs(8 * 3600),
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
        }
    }

    fn assert_terminal(state: &State, phase: Phase, revision: u64, error: &str) {
        assert_eq!(
            serde_json::to_value(state.phase).unwrap(),
            serde_json::to_value(phase).unwrap()
        );
        assert_eq!(state.revision, revision);
        assert_eq!(state.error.as_deref(), Some(error));
    }

    #[test]
    fn pending_eof_before_expiry_is_expired() {
        let mut state = state(Phase::Pending, 1);
        state.fail(&Error::new("transport_closed", "控制连接已结束"));
        assert_terminal(&state, Phase::Expired, 2, "authorization_expired");
        state.terminate(Phase::Expired, None);
        assert_terminal(&state, Phase::Expired, 2, "authorization_expired");
    }

    #[test]
    fn pending_expiry_before_eof_keeps_reason_and_revision() {
        let mut state = state(Phase::Pending, 1);
        state.terminate(Phase::Expired, None);
        state.fail(&Error::new("transport_closed", "控制连接已结束"));
        assert_terminal(&state, Phase::Expired, 2, "authorization_expired");
    }

    #[test]
    fn pending_native_close_and_cancel_errors_expire() {
        for code in ["transport_closed", "closed", "cancelled", "canceled"] {
            let mut state = state(Phase::Pending, 1);
            state.fail(&Error::new(code, "控制连接已结束"));
            assert_terminal(&state, Phase::Expired, 2, "authorization_expired");
        }
    }

    #[test]
    fn accepted_and_active_connection_failures_stay_closed() {
        for (phase, revision) in [(Phase::Accepted, 2), (Phase::Active, 3)] {
            for code in ["transport_closed", "closed", "cancelled", "canceled"] {
                let mut state = state(phase, revision);
                state.fail(&Error::new(code, "控制连接已结束"));
                state.terminate(Phase::Expired, None);
                assert_terminal(&state, Phase::Closed, revision + 1, code);
            }
        }
    }

    #[test]
    fn explicit_terminal_states_survive_late_wire_failure() {
        for (phase, code) in [
            (Phase::Rejected, "authorization_denied"),
            (Phase::Cancelled, "cancelled"),
            (Phase::Expired, "authorization_expired"),
            (Phase::Closed, "transport_closed"),
        ] {
            let mut state = state(Phase::Pending, 1);
            state.terminate(phase, None);
            state.fail(&Error::new("canceled", "原生收包已取消"));
            state.terminate(Phase::Expired, None);
            assert_terminal(&state, phase, 2, code);
        }
    }

    #[test]
    fn pending_identity_and_protocol_failures_keep_their_reason() {
        for code in ["identity_changed", "permission_denied", "stale_generation"] {
            let mut state = state(Phase::Pending, 1);
            state.fail(&Error::new(code, "申请校验失败"));
            state.terminate(Phase::Expired, None);
            state.fail(&Error::new("transport_closed", "控制连接已结束"));
            assert_terminal(&state, Phase::Closed, 2, code);
        }
    }
}
