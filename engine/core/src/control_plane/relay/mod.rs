// SPDX-License-Identifier: AGPL-3.0-only
pub(in crate::control_plane) mod credentials;
#[cfg(test)]
#[path = "../../../tests/relay/credentials.rs"]
mod tests;
use super::{
    lease_state::{MediaLease, ServerClock},
    material, number, text, AuthenticatedSessionRef, Profile, SessionGrant,
};
use crate::{Error, Result};
use ornova::{
    transport::relay::{AllocationLease, TurnAllocation},
    CancelHandle,
};
use serde_json::{json, Value};
use std::{
    sync::{atomic::AtomicBool, Arc},
    time::Duration,
};

pub(super) struct Prepared {
    pub allocation: TurnAllocation,
    pub lifetime: Lifetime,
}
pub(super) struct Lifetime {
    profile: Arc<Profile>,
    sponsored: bool,
    id: String,
    cancel: CancelHandle,
    lease: Option<AllocationLease>,
}
impl Drop for Lifetime {
    fn drop(&mut self) {
        self.cancel.cancel();
        if self.sponsored {
            return;
        }
        let p = self.profile.clone();
        let id = self.id.clone();
        // 本地数据已停止；远端撤销使用原profile设备token，不更新任何公开状态。
        let _ = std::thread::Builder::new()
            .name("oreach-turn-revoke".into())
            .spawn(move || {
                let _ = p.source.request(
                    "DELETE",
                    &format!("/v0/sessions/{id}/relay"),
                    Some(&p.device_token),
                    None,
                    None,
                    &AtomicBool::new(false),
                    None,
                );
            });
    }
}
impl Lifetime {
    pub fn watch(&self, reference: AuthenticatedSessionRef) -> Result<()> {
        let lease = self.lease.clone().ok_or_else(Error::unavailable)?;
        let cancel = self.cancel.clone();
        std::thread::Builder::new()
            .name("oreach-turn-lease".into())
            .spawn(move || {
                while !cancel.is_cancelled() {
                    let result = reference.validate().and_then(|_| {
                        let until = reference
                            .authorization
                            .lock()
                            .map_err(|_| Error::io())?
                            .deadline();
                        lease
                            .confirm_until(until)
                            .map_err(oreach_mini_backend::failure)
                            .map_err(Into::into)
                    });
                    if let Err(error) = &result {
                        eprintln!("relay allocation 监视中止: {}", error.code);
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
                reference.revoke();
                cancel.cancel();
            })
            .map_err(|_| Error::io())?;
        Ok(())
    }
}
pub(super) fn prepare(
    p: Arc<Profile>,
    identity: &ornova::Identity,
    session: &Value,
    clock: ServerClock,
    cancel: &AtomicBool,
    signal: CancelHandle,
) -> Result<Prepared> {
    SessionGrant::MediaSession.check(session)?;
    if session["state"] != "accepted"
        || MediaLease::parse(session, clock.upper())?.is_none()
        || material::coordination_expiry(session)? <= clock.upper()
    {
        return Err(Error::new(
            "authorization_denied",
            "TURN需要协调窗口内明确批准的可续租媒体",
        ));
    }
    let mut lifetime = Lifetime {
        profile: p.clone(),
        sponsored: session["route_kind"] == "sponsored",
        id: text(session, "session_id")?.into(),
        cancel: signal.clone(),
        lease: None,
    };
    let config = if session["route_kind"] == "sponsored" {
        super::sponsored::credentials(identity, session, clock, cancel)?
    } else {
        credentials::fetch(&p, session, clock, cancel)?
    };
    let allocation = TurnAllocation::allocate(config, signal, Duration::from_secs(8))
        .map_err(oreach_mini_backend::failure)?;
    lifetime.lease = Some(allocation.lease());
    p.check()?;
    Ok(Prepared {
        allocation,
        lifetime,
    })
}
pub(super) fn candidate(prepared: &Prepared, session: &Value, clock: ServerClock) -> Result<Value> {
    let address = prepared.allocation.local_addr();
    let expires = (clock.lower() + 55)
        .min(number(session, "expires_at")?)
        .min(material::coordination_expiry(session)?);
    if expires <= clock.upper() {
        return Err(Error::new("session_expired", "中继候选窗口已关闭"));
    }
    Ok(
        json!({"kind":"relay","transport":"udp","address":address.ip().to_string(),"port":address.port(),"expires_at":expires}),
    )
}
