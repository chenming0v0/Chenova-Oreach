// SPDX-License-Identifier: AGPL-3.0-only
use super::{now, number, public_session, text, Profile};
use crate::{Error, Result};
use serde_json::{json, Value};
use std::{
    sync::{atomic::Ordering, Arc},
    time::{Duration, Instant},
};

pub(super) fn spawn(p: Arc<Profile>) -> Result<()> {
    std::thread::Builder::new()
        .name("oreach-control".into())
        .spawn(move || {
            while p.check().is_ok() {
                if let Err(error) = tick(&p) {
                    if error.code == "cancelled" || p.cancel.load(Ordering::Acquire) {
                        break;
                    }
                    let delay = retry_seconds(&p, &error);
                    let mut s = p.state.lock().unwrap_or_else(|e| e.into_inner());
                    if error.code == "rate_limited" {
                        s.poll_at = s
                            .poll_at
                            .max(Instant::now() + Duration::from_secs(delay + 1));
                    }
                    s.heartbeat_error = Some(error);
                    s.heartbeat_at = Instant::now() + Duration::from_secs(delay.max(30));
                }
                for _ in 0..10 {
                    if p.cancel.load(Ordering::Acquire) {
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(25));
                }
            }
            p.stop();
        })
        .map_err(|_| Error::io())?;
    Ok(())
}
fn retry_seconds(p: &Profile, error: &Error) -> u64 {
    if error.code == "rate_limited" {
        p.retry_after.load(Ordering::Acquire) + now().unwrap_or(0) % 3
    } else {
        10
    }
}

pub(super) fn next_lease_delay(
    heartbeat: u64,
    now: i64,
    listening_until: i64,
    same_account_host: bool,
) -> u64 {
    if !same_account_host {
        return heartbeat;
    }
    if listening_until <= now {
        return 1;
    }
    let reopen_in = listening_until.saturating_sub(now).saturating_add(1) as u64;
    heartbeat.min(reopen_in).max(1)
}

pub(super) fn renew(p: &Profile) -> Result<Value> {
    let _lease = p
        .lease_io
        .try_lock()
        .map_err(|_| Error::new("invalid_state", "租约操作正在执行"))?;
    let desired = p.desired_listen.load(Ordering::Acquire);
    {
        let s = p.state.lock().map_err(|_| Error::io())?;
        if s.lease.get("lease_expires_at").is_some() && Instant::now() < s.heartbeat_at {
            return Ok(
                json!({"lease":s.lease,"listening_until":s.listening_until,"requested_listening_until":desired,"update_pending":true}),
            );
        }
    }
    let current = now()?;
    let seconds = if p.same_account_host {
        120
    } else {
        desired.saturating_sub(current).min(120)
    };
    let body = if seconds > 0 {
        json!({"accepting_sessions":true,"listen_window_seconds":seconds})
    } else {
        json!({"accepting_sessions":false})
    };
    let lease = p.api(
        "PUT",
        &format!("/v0/devices/{}/lease", text(&p.device, "device_id")?),
        Some(body),
        None,
    )?;
    number(&lease, "lease_expires_at")?;
    let heartbeat = number(&lease, "heartbeat_after_seconds")?.max(30);
    let until = lease["listening_until"].as_u64().unwrap_or(0);
    let after = now()?;
    let mut s = p.state.lock().map_err(|_| Error::io())?;
    s.listening_until = if p.same_account_host {
        until
    } else {
        until.min(p.desired_listen.load(Ordering::Acquire))
    };
    s.polling_until = s.polling_until.max(until);
    let delay = if p.same_account_host {
        // Onexus 不延长仍有效的 listening_until；临近到期时按 window+1s 重开，避免 30s 盲窗。
        next_lease_delay(
            heartbeat,
            after.min(i64::MAX as u64) as i64,
            until.min(i64::MAX as u64) as i64,
            true,
        )
    } else {
        heartbeat + 1
    };
    s.heartbeat_at = Instant::now() + Duration::from_secs(delay);
    s.lease = lease.clone();
    s.heartbeat_error = None;
    Ok(lease)
}

fn tick(p: &Profile) -> Result<()> {
    let time = now()?;
    let heartbeat = {
        let mut s = p.state.lock().map_err(|_| Error::io())?;
        if s.listening_until <= time {
            s.listening_until = 0;
        }
        Instant::now() >= s.heartbeat_at
    };
    if heartbeat {
        let token = p.account_token();
        match p.source.request(
            "GET",
            "/v0/account",
            Some(&token),
            None,
            None,
            &p.cancel,
            Some(&p.retry_after),
        ) {
            Ok(account) if account["account_id"] == p.account["account_id"] => {}
            Ok(_) => {
                p.stop();
                return Err(Error::new("identity_changed", "账号身份变化"));
            }
            // 慢请求期间 App 已续期，下轮使用新令牌重新验证。
            Err(e) if e.code == "unauthorized" && p.account_token().as_str() != token.as_str() => {
                return Ok(());
            }
            Err(e) => {
                // 账号访问令牌可能刚过期或设备刚从休眠恢复；等待 App 续期前暂停续租，保留原设备和会话。
                if e.code == "permission_denied" {
                    p.stop();
                }
                return Err(e);
            }
        }
        renew(p)?;
    }
    // 续租可能刚打开窗口，慢请求也可能耗尽旧窗口。按最新状态决定是否轮询。
    let (recover, cursor) = {
        let mut s = p.state.lock().map_err(|_| Error::io())?;
        let current = now()?;
        let keep_polling = p.same_account_host
            && s.lease["lease_expires_at"]
                .as_u64()
                .is_some_and(|expires| expires > current);
        if s.polling_until <= current && !keep_polling {
            s.mailbox_error = None;
            return Ok(());
        }
        if Instant::now() < s.poll_at
            || s.heartbeat_error
                .as_ref()
                .is_some_and(|e| e.code == "unauthorized")
        {
            return Ok(());
        }
        (s.recover_cursor, s.cursor.clone())
    };
    if let Err(error) = poll_mailbox(p, recover, cursor.as_deref()) {
        if error.code == "cancelled" || p.cancel.load(Ordering::Acquire) {
            return Err(error);
        }
        // 邮箱失败不能不断推迟设备续租，也不能覆盖等待 App 恢复的账号错误。
        let retry_at = Instant::now() + Duration::from_secs(retry_seconds(p, &error) + 1);
        let mut s = p.state.lock().map_err(|_| Error::io())?;
        s.mailbox_failed(error, retry_at);
    }
    Ok(())
}

fn poll_mailbox(p: &Profile, recover: bool, cursor: Option<&str>) -> Result<()> {
    let path = page_path("/v0/mailbox", cursor);
    let page = match p.api("GET", &path, None, None) {
        Err(e) if e.code == "poll_window_closed" => {
            let mut s = p.state.lock().map_err(|_| Error::io())?;
            s.polling_until = 0;
            s.poll_at = s.poll_at.max(Instant::now() + Duration::from_secs(2));
            s.mailbox_error = None;
            return Ok(());
        }
        Err(e) if e.code == "cursor_expired" => {
            let mut s = p.state.lock().map_err(|_| Error::io())?;
            s.cursor = None;
            s.recover_cursor = true;
            s.poll_at = Instant::now() + Duration::from_secs(4);
            return Ok(());
        }
        result => result?,
    };
    let next = text(&page, "next_cursor")?.to_owned();
    {
        let mut s = p.state.lock().map_err(|_| Error::io())?;
        s.poll_at =
            Instant::now() + Duration::from_millis(number(&page, "poll_after_ms")?.max(2000));
        s.polling_until = number(&page, "polling_until")?;
    }
    // 先保留新邮箱水位，再恢复快照；恢复失败保留标记，下轮继续恢复。
    if recover {
        p.state.lock().map_err(|_| Error::io())?.cursor = Some(next.clone());
        recover_sessions(p)?;
        p.state.lock().map_err(|_| Error::io())?.recover_cursor = false;
    }
    for event in page["items"]
        .as_array()
        .ok_or_else(|| Error::invalid("邮箱响应无效"))?
    {
        let id = text(event, "session_id")?;
        super::hex_bytes::<16>(id)?;
        let old = p
            .state
            .lock()
            .map_err(|_| Error::io())?
            .sessions
            .get(id)
            .and_then(|v| v["revision"].as_u64())
            .unwrap_or(0);
        if number(event, "session_revision")? <= old {
            continue;
        }
        match p.api("GET", &format!("/v0/sessions/{id}"), None, None) {
            Ok(v) => {
                if v["session_id"] != id || event["requested_grant"] != v["requested_grant"] {
                    p.cancel_transport();
                    return Err(Error::new("permission_denied", "邮箱与会话权限不一致"));
                }
                store_session(p, v)?;
            }
            Err(e) if e.code == "not_found" || e.code == "session_expired" => {
                if p.active_session.lock().map_err(|_| Error::io())?.as_deref() == Some(id) {
                    p.cancel_transport();
                }
            }
            Err(e) => return Err(e),
        }
    }
    let mut s = p.state.lock().map_err(|_| Error::io())?;
    s.cursor = Some(next);
    s.mailbox_error = None;
    Ok(())
}
pub(crate) fn store_session(p: &Profile, v: Value) -> Result<()> {
    let id = text(&v, "session_id")?.to_owned();
    super::hex_bytes::<16>(&id)?;
    let local = text(&p.device, "device_id")?;
    if v["initiator"]["device_id"] != local && v["target"]["device_id"] != local {
        return Err(Error::new("permission_denied", "会话不属于当前设备"));
    }
    let _: super::SessionGrant = serde_json::from_value(v["requested_grant"].clone())
        .map_err(|_| Error::new("permission_denied", "会话业务权限无效"))?;
    let revision = number(&v, "revision")?;
    let active_reference = p.active_reference.lock().map_err(|_| Error::io())?;
    let reference = active_reference.as_ref().filter(|r| r.session_id() == id);
    if let Some(reference) = reference {
        if let Err(error) = reference.apply(p, &v) {
            drop(active_reference);
            p.cancel_transport();
            return Err(error);
        }
    }
    let terminal = !matches!(text(&v, "state")?, "pending" | "accepted")
        || reference.map_or_else(
            || number(&v, "expires_at").map(|t| t <= now().unwrap_or(u64::MAX)),
            |r| Ok(r.validate().is_err()),
        )?;
    let mut s = p.state.lock().map_err(|_| Error::io())?;
    if !terminal
        && s.sessions
            .get(&id)
            .and_then(|x| x["revision"].as_u64())
            .unwrap_or(0)
            > revision
    {
        return Ok(());
    }
    if !terminal
        && s.sessions.get(&id).is_some_and(|old| {
            matches!(
                old["state"].as_str(),
                Some("closed" | "rejected" | "expired")
            )
        })
    {
        return Ok(());
    }
    if s.sessions
        .get(&id)
        .is_some_and(|old| old["requested_grant"] != v["requested_grant"])
    {
        drop(s);
        drop(active_reference);
        p.cancel_transport();
        return Err(Error::new("permission_denied", "会话权限在建立后发生变化"));
    }
    s.sessions
        .retain(|_, v| v["expires_at"].as_u64().unwrap_or(0) + 300 > now().unwrap_or(u64::MAX));
    if s.sessions.len() >= 400 && !s.sessions.contains_key(&id) {
        return Err(Error::new("unavailable", "本地会话缓存已满"));
    }
    if reference.is_some() && !terminal {
        s.polling_until = s.polling_until.max(number(&v, "expires_at")?);
    }
    s.sessions.insert(id.clone(), public_session(v));
    drop(s);
    drop(active_reference);
    if terminal {
        p.approved.lock().map_err(|_| Error::io())?.remove(&id);
        // pending拒绝由建立循环返回authorization_denied；已接受的握手和连接立即取消。
        let active = p.active_session.lock().map_err(|_| Error::io())?.clone();
        if active.as_deref() == Some(id.as_str()) && p.established.load(Ordering::Acquire) {
            p.cancel_transport();
        }
    }
    Ok(())
}
fn recover_sessions(p: &Profile) -> Result<()> {
    let mut cursor = None;
    for _ in 0..8 {
        let page = p.api(
            "GET",
            &page_path("/v0/sessions", cursor.as_deref()),
            None,
            None,
        )?;
        for v in page["items"]
            .as_array()
            .ok_or_else(|| Error::invalid("会话列表无效"))?
        {
            store_session(p, v.clone())?;
        }
        cursor = page["next_cursor"].as_str().map(str::to_owned);
        if cursor.is_none() {
            return Ok(());
        }
    }
    Err(Error::new("unavailable", "会话恢复页数超过设备配额"))
}
pub(super) fn recover_previous(p: &Profile) -> Result<()> {
    // 注册会撤销旧会话；只恢复公开快照，不重新激活旧 admission/context。
    recover_sessions(p)
}
pub(crate) fn page_path(base: &str, cursor: Option<&str>) -> String {
    let mut url = reqwest::Url::parse("https://cursor.invalid").expect("固定URL有效");
    url.set_path(base);
    url.query_pairs_mut().append_pair("limit", "50");
    if let Some(c) = cursor {
        url.query_pairs_mut().append_pair("cursor", c);
    }
    format!("{}?{}", url.path(), url.query().unwrap_or_default())
}
