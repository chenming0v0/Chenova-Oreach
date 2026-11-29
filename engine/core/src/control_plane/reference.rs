// SPDX-License-Identifier: AGPL-3.0-only
use super::{lease_state::SessionAuthorization, Profile};
use crate::{Error, Result};
use serde_json::Value;
use std::{
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex, Weak,
    },
    time::Instant,
};

/// 已认证业务会话的只读引用；克隆共享当前授权期限，失效后不得重新激活。
#[derive(Clone)]
pub struct AuthenticatedSessionRef {
    pub(crate) profile: Weak<Profile>,
    pub(super) epoch: String,
    pub(crate) cancelled: Arc<AtomicBool>,
    pub(crate) session_id: String,
    pub(crate) peer_device_id: String,
    pub(crate) peer_public_key: [u8; 32],
    pub(crate) route_id: String,
    pub(super) authorization: Arc<Mutex<SessionAuthorization>>,
    pub(crate) grant: super::SessionGrant,
}
impl AuthenticatedSessionRef {
    pub fn validate(&self) -> Result<()> {
        let result = (|| {
            let p = self.profile.upgrade().ok_or_else(Error::unavailable)?;
            p.check()?;
            if p.epoch != self.epoch || self.cancelled.load(Ordering::Acquire) {
                return Err(Error::unavailable());
            }
            self.authorization
                .lock()
                .map_err(|_| Error::io())?
                .validate(Instant::now())
        })();
        if result.is_err() {
            self.revoke();
        }
        result
    }
    /// 返回最近可信Session快照确认的Unix秒截止；validate使用单调时钟执行。
    pub fn expires_at(&self) -> Result<u64> {
        self.validate()?;
        Ok(self
            .authorization
            .lock()
            .map_err(|_| Error::io())?
            .expires_at)
    }
    pub(super) fn revoke(&self) {
        self.cancelled.store(true, Ordering::Release);
        self.authorization
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .revoke();
    }
    pub(super) fn apply(&self, p: &Profile, value: &Value) -> Result<()> {
        let bound = self
            .profile
            .upgrade()
            .is_some_and(|old| std::ptr::eq(Arc::as_ptr(&old), p));
        if !bound || p.epoch != self.epoch || p.check().is_err() {
            self.revoke();
            return Err(Error::new("unauthorized", "媒体配置或登记世代已变化"));
        }
        let result = self
            .authorization
            .lock()
            .map_err(|_| Error::io())?
            .apply(value);
        if result.is_err() || self.validate().is_err() {
            self.revoke();
        }
        result.map(|_| ())
    }
    pub fn session_id(&self) -> &str {
        &self.session_id
    }
    pub fn peer_device_id(&self) -> &str {
        &self.peer_device_id
    }
    pub fn peer_public_key(&self) -> [u8; 32] {
        self.peer_public_key
    }
    pub fn route_id(&self) -> &str {
        &self.route_id
    }
    pub fn grant(&self) -> &str {
        self.grant.as_str()
    }
}
