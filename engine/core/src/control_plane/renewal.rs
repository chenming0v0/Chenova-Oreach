// SPDX-License-Identifier: AGPL-3.0-only
use super::{polling, AuthenticatedSessionRef, Profile};
use crate::{session, Error, Result};
use serde_json::json;
use std::{
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::{Duration, Instant},
};

/// 服务端续租窗口为30秒，本地保守截止会提前1秒；提前到20秒续租，避免边界竞态。
const RENEW_INTERVAL_SECONDS: u64 = 20;

/// 网络线程与本地到期监视分离；退出无需等待HTTP，迟到响应仍须经过共享授权检查。
pub(super) fn spawn(
    p: Arc<Profile>,
    reference: AuthenticatedSessionRef,
    lease: Arc<oreach_media_api::SessionLease>,
    snapshot: session::Snapshot,
    owner: Option<Arc<super::sponsored::Owner>>,
) -> Result<()> {
    if reference
        .authorization
        .lock()
        .map_err(|_| Error::io())?
        .lease
        .is_none()
    {
        return Ok(());
    }
    std::thread::Builder::new()
        .name("oreach-media-lease".into())
        .spawn(move || {
            let mut next = Instant::now() + Duration::from_secs(RENEW_INTERVAL_SECONDS);
            while reference.validate().is_ok() && lease.validate().is_ok() {
                if Instant::now() < next {
                    std::thread::sleep(Duration::from_millis(25));
                    continue;
                }
                let started = Instant::now();
                let result = cycle(&p, &reference, &lease, owner.as_deref());
                let delay = match result {
                    Ok(()) => RENEW_INTERVAL_SECONDS,
                    Err(ref e) if e.code == "rate_limited" => {
                        p.retry_after.load(Ordering::Acquire).max(1)
                    }
                    Err(ref e) if matches!(e.code.as_str(), "timeout" | "unavailable" | "io") => 5,
                    Err(_) => {
                        reference.revoke();
                        break;
                    }
                };
                if reference.validate().is_err() || lease.validate().is_err() {
                    break;
                }
                if let Ok(expires) = reference.expires_at() {
                    let mut public = snapshot.lock().unwrap_or_else(|e| e.into_inner());
                    if public["route_id"] == reference.route_id() {
                        public["expires_at"] = json!(expires);
                    }
                }
                next = started + Duration::from_secs(delay);
            }
            if let Err(error) = reference.validate() {
                eprintln!("媒体续租停止: 引用失效 {}", error.code);
            } else if let Err(error) = lease.validate() {
                eprintln!("媒体续租停止: 租约失效 {error:?}");
            }
            reference.revoke();
        })
        .map_err(|_| Error::io())?;
    Ok(())
}
fn cycle(
    p: &Profile,
    reference: &AuthenticatedSessionRef,
    lease: &oreach_media_api::SessionLease,
    owner: Option<&super::sponsored::Owner>,
) -> Result<()> {
    reference.validate()?;
    lease.validate().map_err(crate::media::request_error)?;
    let generation = reference
        .authorization
        .lock()
        .map_err(|_| Error::io())?
        .begin_renewal()?
        .ok_or_else(|| Error::new("invalid_state", "此会话不支持媒体续租"))?;
    let path = format!("/v0/sessions/{}", reference.session_id());
    // 不调用通用mutation：确认前pending_generation保留，所有重试都重放相同代数。
    let renewed = p.api_cancel(
        "PUT",
        &format!("{path}/lease"),
        Some(json!({"expected_grant":"media_session","lease_generation":generation})),
        None,
        &reference.cancelled,
    );
    if let Ok(value) = &renewed {
        reference.validate()?;
        lease.validate().map_err(crate::media::request_error)?;
        if value["session_id"] != reference.session_id() {
            return Err(Error::new("identity_changed", "续租会话ID不匹配"));
        }
        polling::store_session(p, value.clone())?;
    }
    reference.validate()?;
    lease.validate().map_err(crate::media::request_error)?;
    // 无论PUT响应是否丢失都读取当前快照，终态不能被重试成功掩盖。
    let current = p.api_cancel("GET", &path, None, None, &reference.cancelled);
    if let Ok(value) = &current {
        reference.validate()?;
        lease.validate().map_err(crate::media::request_error)?;
        if value["session_id"] != reference.session_id() {
            return Err(Error::new("identity_changed", "续租快照ID不匹配"));
        }
        polling::store_session(p, value.clone())?;
        if let Some(owner) = owner {
            owner.renew(value, &reference.cancelled)?;
        }
    }
    reference.validate()?;
    if let Err(error) = &renewed {
        if !matches!(
            error.code.as_str(),
            "timeout" | "unavailable" | "io" | "rate_limited"
        ) {
            return Err(error.clone());
        }
    }
    current?;
    if reference
        .authorization
        .lock()
        .map_err(|_| Error::io())?
        .renewal_confirmed(generation)
    {
        Ok(())
    } else {
        renewed?;
        Err(Error::new("unavailable", "续租尚未得到当前快照确认"))
    }
}

/// 本地取消已完成后使用旧设备凭据做一次有界撤销；不经过已停止Profile的请求门禁。
pub(super) fn revoke_remote(p: &Profile, id: &str) -> Result<()> {
    let value = p.source.request(
        "DELETE",
        &format!("/v0/sessions/{id}/lease"),
        Some(&p.device_token),
        None,
        None,
        &AtomicBool::new(false),
        None,
    )?;
    // 注销后的旧请求只负责远端撤销，不能重新填充已清空的配置状态。
    if p.check().is_err() {
        return Ok(());
    }
    if value["session_id"] != id
        || !matches!(
            value["state"].as_str(),
            Some("closed" | "rejected" | "expired")
        )
    {
        return Err(Error::new(
            "invalid_response",
            "媒体撤销响应未返回对应会话终态",
        ));
    }
    // 协调轮询可能已随到期停止，必须保存DELETE确认的最终快照。
    polling::store_session(p, value)
}
