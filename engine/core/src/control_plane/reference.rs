// SPDX-License-Identifier: AGPL-3.0-only
use super::Profile;
use crate::{Error, Result};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Weak,
};

/// 已认证诊断会话的只读引用。没有收包、私钥或媒体权限；撤销后校验立即失败。
#[derive(Clone)]
pub struct AuthenticatedSessionRef {
    pub(crate) profile: Weak<Profile>,
    pub(crate) cancelled: Arc<AtomicBool>,
    pub(crate) session_id: String,
    pub(crate) peer_device_id: String,
    pub(crate) peer_public_key: [u8; 32],
    pub(crate) route_id: String,
    pub(crate) expires_at: u64,
}
impl AuthenticatedSessionRef {
    pub fn validate(&self) -> Result<()> {
        let p = self.profile.upgrade().ok_or_else(Error::unavailable)?;
        p.check()?;
        if self.cancelled.load(Ordering::Acquire) || super::now()? >= self.expires_at {
            return Err(Error::unavailable());
        }
        Ok(())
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
        "diagnostic_echo"
    }
}
