// SPDX-License-Identifier: AGPL-3.0-only
use super::{material, number, text, SessionGrant};
use crate::{Error, Result};
use serde::Deserialize;
use serde_json::Value;
use std::time::{Duration, Instant};

/// 服务端秒级时间的保守上界；从请求发出时计时，网络往返不会增加可用期限。
#[derive(Clone, Copy)]
pub(super) struct ServerClock {
    sent: Instant,
    received: Instant,
    seconds: u64,
}
impl ServerClock {
    pub fn new(sent: Instant, seconds: u64) -> Self {
        Self {
            sent,
            received: Instant::now(),
            seconds,
        }
    }
    pub fn lower(&self) -> u64 {
        self.seconds
            .saturating_add(self.received.elapsed().as_secs())
    }
    pub fn upper(&self) -> u64 {
        self.seconds
            .saturating_add(1)
            .saturating_add(self.sent.elapsed().as_secs())
    }
    pub fn deadline(&self, expires: u64) -> Result<Instant> {
        self.sent
            .checked_add(Duration::from_secs(
                expires.saturating_sub(self.seconds.saturating_add(1)),
            ))
            .ok_or_else(|| Error::new("invalid_response", "授权期限无效"))
    }
}

#[derive(Clone, Debug, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub(super) struct MediaLease {
    pub max_expires_at: u64,
    pub renew_after_seconds: u64,
    pub initiator_expires_at: u64,
    pub target_expires_at: u64,
    pub initiator_generation: u64,
    pub target_generation: u64,
}
impl MediaLease {
    pub fn parse(v: &Value, time: u64) -> Result<Option<Self>> {
        let Some(raw) = v.get("media_lease") else {
            return Ok(None);
        };
        let lease: Self = serde_json::from_value(raw.clone())
            .map_err(|_| Error::new("invalid_response", "媒体租约字段无效"))?;
        let coordination = number(v, "coordination_expires_at")?;
        let approved_at = coordination
            .checked_sub(120)
            .ok_or_else(|| Error::new("invalid_response", "协调截止无效"))?;
        if v["requested_grant"] != "media_session"
            || lease.renew_after_seconds != 30
            || lease.max_expires_at != approved_at.saturating_add(28800)
            || approved_at < number(v, "created_at")?
            || lease.initiator_generation > 2147483647
            || lease.target_generation > 2147483647
            || [lease.initiator_expires_at, lease.target_expires_at]
                .iter()
                .any(|&t| {
                    t < coordination || t > lease.max_expires_at || t > time.saturating_add(120)
                })
            || number(v, "expires_at")?
                != lease
                    .initiator_expires_at
                    .min(lease.target_expires_at)
                    .min(lease.max_expires_at)
        {
            return Err(Error::new(
                "permission_denied",
                "媒体租约期限、代数或共同截止不符合合同",
            ));
        }
        Ok(Some(lease))
    }
    fn generation(&self, initiator: bool) -> u64 {
        if initiator {
            self.initiator_generation
        } else {
            self.target_generation
        }
    }
}

pub(super) struct SessionAuthorization {
    session_id: String,
    initiator_key: [u8; 32],
    target_key: [u8; 32],
    grant: SessionGrant,
    coordination: u64,
    created_at: u64,
    initiator: bool,
    clock: ServerClock,
    pub revision: u64,
    pub expires_at: u64,
    deadline: Instant,
    pub lease: Option<MediaLease>,
    pending_generation: Option<u64>,
    revoked: bool,
}
impl SessionAuthorization {
    pub fn new(
        v: &Value,
        initiator: bool,
        grant: SessionGrant,
        clock: ServerClock,
    ) -> Result<Self> {
        grant.check(v)?;
        if v["state"] != "accepted" || v["wire_version"] != ornova::PROTOCOL {
            return Err(Error::new("authorization_denied", "媒体尚未批准"));
        }
        let expires_at = number(v, "expires_at")?;
        let lease = MediaLease::parse(v, clock.upper())?;
        let coordination = material::coordination_expiry(v)?;
        if lease.is_none() && (expires_at != coordination || expires_at > clock.upper() + 120) {
            return Err(Error::new("permission_denied", "固定授权期限发生变化"));
        }
        let mut state = Self {
            session_id: text(v, "session_id")?.into(),
            initiator_key: material::peer(&v["initiator"])?,
            target_key: material::peer(&v["target"])?,
            grant,
            coordination,
            created_at: number(v, "created_at")?,
            initiator,
            clock,
            revision: number(v, "revision")?,
            expires_at,
            deadline: clock.deadline(expires_at)?,
            lease,
            pending_generation: None,
            revoked: false,
        };
        state.validate(Instant::now())?;
        Ok(state)
    }
    pub fn validate(&mut self, at: Instant) -> Result<()> {
        if at >= self.deadline {
            if !self.revoked {
                eprintln!("session authorization 截止已过: revision={}", self.revision);
            }
            self.revoked = true;
        }
        if self.revoked {
            return Err(Error::unavailable());
        }
        Ok(())
    }
    pub fn deadline(&self) -> Instant {
        self.deadline
    }
    pub fn revoke(&mut self) {
        if !self.revoked {
            eprintln!(
                "session authorization 被吊销: revision={} 剩余={:?}",
                self.revision,
                self.deadline.saturating_duration_since(Instant::now())
            );
        }
        self.revoked = true;
    }
    pub fn begin_renewal(&mut self) -> Result<Option<u64>> {
        self.validate(Instant::now())?;
        let Some(lease) = &self.lease else {
            return Ok(None);
        };
        // 请求未得到可信确认时始终重发同代；邮箱GET也可确认响应丢失的提交。
        let next = *self
            .pending_generation
            .get_or_insert(lease.generation(self.initiator) + 1);
        if next > 2147483647 {
            return Err(Error::new("session_expired", "媒体租约代数已用尽"));
        }
        Ok(Some(next))
    }
    pub fn renewal_confirmed(&self, generation: u64) -> bool {
        self.lease
            .as_ref()
            .is_some_and(|l| l.generation(self.initiator) >= generation)
    }
    pub fn apply(&mut self, v: &Value) -> Result<bool> {
        let result = self.apply_checked(v);
        if let Err(error) = &result {
            eprintln!(
                "session authorization apply 失败: revision={:?} state={:?} expires={:?} error={} {}",
                v.get("revision"),
                v.get("state"),
                v.get("expires_at"),
                error.code,
                error.message
            );
            self.revoke();
        }
        result
    }
    fn apply_checked(&mut self, v: &Value) -> Result<bool> {
        if text(v, "session_id")? != self.session_id
            || v["wire_version"] != ornova::PROTOCOL
            || material::peer(&v["initiator"])? != self.initiator_key
            || material::peer(&v["target"])? != self.target_key
            || number(v, "created_at")? != self.created_at
        {
            return Err(Error::new(
                "identity_changed",
                "媒体快照与批准会话身份不匹配",
            ));
        }
        self.grant.check(v)?;
        // 终态优先于revision；即使迟到的终态也不得被accepted覆盖。
        if matches!(text(v, "state")?, "closed" | "rejected" | "expired") {
            self.revoke();
            return Ok(false);
        }
        self.validate(Instant::now())?;
        let revision = number(v, "revision")?;
        if revision < self.revision {
            return Ok(false);
        }
        if v["state"] != "accepted" || material::coordination_expiry(v)? != self.coordination {
            return Err(Error::new(
                "permission_denied",
                "已批准媒体状态或协调截止变化",
            ));
        }
        let lease = MediaLease::parse(v, self.clock.upper())?;
        let expires = number(v, "expires_at")?;
        match (&self.lease, &lease) {
            (Some(old), Some(new)) => {
                let own = new.generation(self.initiator);
                let allowed = self
                    .pending_generation
                    .unwrap_or(old.generation(self.initiator));
                if new.max_expires_at != old.max_expires_at
                    || new.initiator_generation < old.initiator_generation
                    || new.target_generation < old.target_generation
                    || new.initiator_expires_at < old.initiator_expires_at
                    || new.target_expires_at < old.target_expires_at
                    || (new.initiator_generation == old.initiator_generation
                        && new.initiator_expires_at != old.initiator_expires_at)
                    || (new.target_generation == old.target_generation
                        && new.target_expires_at != old.target_expires_at)
                    || own > allowed
                {
                    return Err(Error::new(
                        "permission_denied",
                        "媒体租约代数或固定上限变化",
                    ));
                }
            }
            (None, None) if expires == self.expires_at => {}
            _ => {
                return Err(Error::new(
                    "permission_denied",
                    "旧会话不能自动获得续租权限",
                ));
            }
        }
        if expires < self.expires_at
            || (revision == self.revision && (expires != self.expires_at || lease != self.lease))
        {
            return Err(Error::new("permission_denied", "媒体快照修订与期限不一致"));
        }
        self.deadline = self.clock.deadline(expires)?;
        eprintln!(
            "session authorization 更新: revision={revision} expires={expires} 剩余={:?}",
            self.deadline.saturating_duration_since(Instant::now())
        );
        self.expires_at = expires;
        self.revision = revision;
        self.lease = lease;
        if self
            .pending_generation
            .is_some_and(|g| self.renewal_confirmed(g))
        {
            self.pending_generation = None;
        }
        self.validate(Instant::now())?;
        Ok(true)
    }
}
