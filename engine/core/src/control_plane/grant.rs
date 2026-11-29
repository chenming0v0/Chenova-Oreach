// SPDX-License-Identifier: AGPL-3.0-only
use super::{number, text};
use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use serde_json::Value;

/// 本机明确选择的业务用途；省略字段仅兼容原诊断调用。
#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum SessionGrant {
    #[default]
    DiagnosticEcho,
    MediaSession,
}
impl SessionGrant {
    pub fn transport(self) -> ornova::Grant {
        match self {
            Self::DiagnosticEcho => ornova::Grant::DiagnosticEcho,
            Self::MediaSession => ornova::Grant::MediaSession,
        }
    }
    pub fn as_str(self) -> &'static str {
        self.transport().as_str()
    }
    pub(crate) fn check(self, value: &Value) -> Result<()> {
        if value["requested_grant"] != self.as_str() {
            return Err(Error::new(
                "permission_denied",
                "会话权限与本机明确选择不一致",
            ));
        }
        Ok(())
    }
}

/// 保留消费标记，幂等批准重放不能重新生成已消费的本机同意。
pub(crate) struct LocalApproval {
    pub session_id: String,
    pub pending_revision: u64,
    pub accepted_revision: u64,
    pub peer_key: [u8; 32],
    pub grant: SessionGrant,
    pub consumed: bool,
}
impl LocalApproval {
    pub fn consume(&mut self, value: &Value, peer: [u8; 32], grant: SessionGrant) -> Result<()> {
        grant.check(value)?;
        if self.consumed
            || text(value, "session_id")? != self.session_id
            || self.peer_key != peer
            || self.grant != grant
            || value["state"] != "accepted"
            || self.accepted_revision <= self.pending_revision
            || number(value, "revision")? < self.accepted_revision
        {
            return Err(Error::new(
                "permission_denied",
                "没有匹配会话、修订、对端与权限的本机批准",
            ));
        }
        self.consumed = true;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    fn approval() -> LocalApproval {
        LocalApproval {
            session_id: "11".repeat(16),
            pending_revision: 1,
            accepted_revision: 2,
            peer_key: [7; 32],
            grant: SessionGrant::MediaSession,
            consumed: false,
        }
    }
    fn accepted() -> Value {
        json!({"session_id":"11".repeat(16),"revision":3,"state":"accepted","requested_grant":"media_session"})
    }
    #[test]
    fn approval_binds_session_revision_peer_grant_and_is_consumed_once() {
        let mut approval = approval();
        let value = accepted();
        for (field, bad) in [
            ("session_id", json!("22".repeat(16))),
            ("revision", json!(1)),
            ("state", json!("closed")),
            ("requested_grant", json!("diagnostic_echo")),
        ] {
            let mut wrong = value.clone();
            wrong[field] = bad;
            assert!(approval
                .consume(&wrong, [7; 32], SessionGrant::MediaSession)
                .is_err());
            assert!(!approval.consumed);
        }
        assert!(approval
            .consume(&value, [8; 32], SessionGrant::MediaSession)
            .is_err());
        assert!(approval
            .consume(&value, [7; 32], SessionGrant::DiagnosticEcho)
            .is_err());
        approval
            .consume(&value, [7; 32], SessionGrant::MediaSession)
            .unwrap();
        assert!(approval
            .consume(&value, [7; 32], SessionGrant::MediaSession)
            .is_err());
    }
}
