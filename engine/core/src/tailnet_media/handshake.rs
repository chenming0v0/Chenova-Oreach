// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    identity::Identity,
    protocol::*,
    service::{self, Entry, Service},
    session::{Phase, Session},
    wire::{Channel, Reader},
};
use crate::{media::MediaManager, tunnel::Runtime, Error, Result};
use oreach_media_api::{Generation, MediaRole, SchemaVersion, StreamControlProfile};
use serde_json::json;
use std::{
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

fn epoch(runtime: &Runtime, generation: u64) -> String {
    format!("{}:{generation}", runtime.epoch)
}
fn context_matches(message: Message, context: &Context, ready: bool) -> Result<()> {
    let matched = match message {
        Message::Confirm { context: c } if !ready => c == *context,
        Message::Ready { context: c } if ready => c == *context,
        Message::Reject { code } => return Err(Error::new(&code, "对端拒绝了媒体申请")),
        _ => false,
    };
    if matched {
        Ok(())
    } else {
        Err(Error::new("stale_generation", "媒体确认会话不符"))
    }
}
fn stream_v2_fallback(code: &str) -> bool {
    matches!(code, "io" | "timeout" | "closed" | "connection_refused")
}

fn dial_error(error: oreach_tunnel::Error) -> Error {
    match error.code.as_str() {
        "timeout" => Error::new(
            "tailnet_service_timeout",
            "连接对端 TS 远控服务超时，请确认双方 Tailscale 网络正常且 Tailnet 访问规则允许连接",
        ),
        "connection_refused" => Error::new(
            "tailnet_service_unreachable",
            "无法连接对端 TS 远控服务，请确认对端已打开辰夕易达并登录",
        ),
        "io" | "closed" => Error::new(
            "tailnet_service_unreachable",
            "无法连接对端 TS 远控服务，请确认对端已打开辰夕易达并登录，且 Tailnet 访问规则允许连接",
        ),
        _ => super::wire::error(error),
    }
}

pub(crate) fn host(
    service: Arc<Service>,
    runtime: Arc<Runtime>,
    generation: u64,
    channel: Arc<Channel>,
    manager: Option<MediaManager>,
    profile: StreamControlProfile,
    same_account_only: bool,
) {
    let mut installed: Option<Arc<Session>> = None;
    let result = (|| -> Result<Option<(Arc<Session>, Reader, MediaManager)>> {
        let mut reader = Reader::new(channel.clone());
        if profile == StreamControlProfile::StreamV2 {
            super::bootstrap::host(&channel, &mut reader, runtime.clone(), generation)?;
        }
        let message: Message = reader.receive(Duration::from_secs(5))?;
        if let Message::IdentifyDeviceV1 { challenge } = message {
            if !same_account_only || profile != StreamControlProfile::Legacy {
                return Err(Error::new("permission_denied", "仅限同账号默认监听"));
            }
            super::bindings::respond(&runtime, generation, &channel, &mut reader, &challenge)?;
            return Ok(None);
        }
        let Some(manager) = manager else {
            return Err(Error::new("unsupported", "当前设备暂未开启远控监听"));
        };
        let Message::Request {
            schema_version: _,
            session_id,
            client_epoch,
            requested_grant,
        } = message
        else {
            return Err(Error::invalid("首条消息必须是媒体申请"));
        };
        if requested_grant != "media_session"
            || !valid_id(&session_id)
            || client_epoch.is_empty()
            || client_epoch.len() > 128
        {
            return Err(Error::new("permission_denied", "媒体用途或申请标识无效"));
        }
        let identity = Identity::from_source(
            runtime.clone(),
            generation,
            &channel.socket()?.local_address,
            reader.source.ok_or_else(Error::unavailable)?,
        )?;
        if same_account_only {
            identity.require_same_account()?;
        }
        let context = Context {
            schema_version: SchemaVersion,
            session_id: session_id.clone(),
            client_epoch,
            host_epoch: epoch(&runtime, generation),
            generation: Generation(std::num::NonZeroU64::new(1).unwrap()),
            max_datagram_size: DATAGRAM_CAP,
        };
        let session = Session::new(
            context.clone(),
            identity,
            channel.clone(),
            MediaRole::Host,
            random_id()?,
            profile,
        );
        let entry = Arc::new(Entry {
            channel: channel.clone(),
            session: Mutex::new(Some(session.clone())),
            initial: Mutex::new(json!({})),
        });
        service.insert(&session_id, entry)?;
        installed = Some(session.clone());
        channel.send(&Message::Pending {
            context: context.clone(),
        })?;
        let mut refresh = Instant::now();
        loop {
            match session.phase() {
                Phase::Accepted => break,
                Phase::Rejected => {
                    return Err(Error::new("authorization_denied", "本机拒绝媒体申请"))
                }
                _ => session.check()?,
            }
            if Instant::now() >= refresh {
                session.refresh_identity()?;
                refresh = Instant::now() + Duration::from_millis(500);
            }
            // 读取EOF能及时撤销待批准申请；批准前不接受offer或其他业务帧。
            match reader.receive::<Message>(Duration::from_millis(100)) {
                Err(e) if e.code == "timeout" => {}
                Err(e) => return Err(e),
                Ok(_) => return Err(Error::new("permission_denied", "批准前收到额外业务消息")),
            }
        }
        session.refresh_identity()?;
        channel.send(&Message::Accept {
            context: context.clone(),
        })?;
        context_matches(reader.receive(Duration::from_secs(5))?, &context, false)?;
        session.refresh_identity()?;
        session.activate()?;
        channel.send(&Message::Ready { context })?;
        Ok(Some((session, reader, manager)))
    })();
    match result {
        Ok(None) => channel.cancel(),
        Ok(Some((session, reader, manager))) => {
            if let Err(e) = service::install(&session, reader, &manager) {
                session.fail(&e);
                manager.revoke_session(&session.context.session_id);
            } else {
                service::maintain(session, manager);
            }
        }
        Err(e) => {
            let _ = channel.send(&Message::Reject {
                code: e.code.clone(),
            });
            if let Some(session) = installed {
                session.fail(&e);
            }
            channel.cancel();
        }
    }
}
#[allow(clippy::too_many_arguments)]
pub(crate) fn client(
    _service: Arc<Service>,
    runtime: Arc<Runtime>,
    generation: u64,
    peer: String,
    port: u16,
    route_id: String,
    id: String,
    entry: Arc<Entry>,
    manager: MediaManager,
) {
    let result = (|| -> Result<(Arc<Session>, Reader)> {
        runtime.check()?;
        if runtime
            .generation
            .load(std::sync::atomic::Ordering::Acquire)
            != generation
        {
            return Err(Error::new("identity_changed", "选线登录代次已失效"));
        }
        let state = runtime.snapshot()?;
        let target = crate::tailnet_reference::remote_peer(&state, &peer)?;
        runtime
            .bindings
            .require_remote(&state, target, generation)?;
        if port == DEFAULT_PORT && !target.same_account {
            return Err(Error::new(
                "permission_denied",
                "此线路仅支持同一 Tailscale 账号的设备",
            ));
        }
        let ip = target
            .addresses
            .iter()
            .find(|ip| ip.parse::<std::net::IpAddr>().is_ok_and(|ip| ip.is_ipv4()))
            .or(target.addresses.first())
            .ok_or_else(Error::unavailable)?;
        // 只有默认媒体端口探测独立 v2 listener；连接失败之前没有发送应用字节。
        let v2 = if port == DEFAULT_PORT {
            match runtime.node.dial(
                "tcp",
                &peer,
                Some(ip),
                super::bootstrap::STREAM_PORT,
                2000,
                Some(entry.channel.token()),
            ) {
                Ok(socket) => Some(socket),
                Err(e) if !entry.channel.stopped() && stream_v2_fallback(&e.code) => None,
                Err(e) => return Err(super::wire::error(e)),
            }
        } else {
            None
        };
        let (socket, profile) = if let Some(socket) = v2 {
            (socket, StreamControlProfile::StreamV2)
        } else {
            (
                runtime
                    .node
                    .dial(
                        "tcp",
                        &peer,
                        Some(ip),
                        port,
                        5000,
                        Some(entry.channel.token()),
                    )
                    .map_err(dial_error)?,
                StreamControlProfile::Legacy,
            )
        };
        entry.channel.install(socket)?;
        let mut reader = Reader::new(entry.channel.clone());
        if profile == StreamControlProfile::StreamV2 {
            super::bootstrap::client(
                &entry.channel,
                &mut reader,
                runtime.clone(),
                generation,
                &peer,
            )?;
        }
        entry.channel.send(&Message::Request {
            schema_version: SchemaVersion,
            session_id: id.clone(),
            client_epoch: epoch(&runtime, generation),
            requested_grant: "media_session".into(),
        })?;
        let context = match reader.receive(Duration::from_secs(5))? {
            Message::Pending { context } => context,
            Message::Reject { code } => return Err(Error::new(&code, "对端拒绝媒体申请")),
            _ => return Err(Error::invalid("缺少待审批响应")),
        };
        if context.session_id != id
            || context.client_epoch != epoch(&runtime, generation)
            || context.host_epoch.is_empty()
            || context.host_epoch.len() > 128
            || context.generation.0.get() != 1
            || context.max_datagram_size != DATAGRAM_CAP
        {
            return Err(Error::new("stale_generation", "申请响应会话或登录代次不符"));
        }
        let identity = Identity::from_source(
            runtime,
            generation,
            &entry.channel.socket()?.local_address,
            reader.source.ok_or_else(Error::unavailable)?,
        )?;
        if identity.peer_id != peer {
            return Err(Error::new("identity_changed", "连接源不是选定peer"));
        }
        if port == DEFAULT_PORT {
            identity.require_same_account()?;
        }
        let session = Session::new(
            context.clone(),
            identity,
            entry.channel.clone(),
            MediaRole::Client,
            route_id,
            profile,
        );
        entry.attach(session.clone())?;
        let mut refresh = Instant::now();
        loop {
            session.check()?;
            if Instant::now() >= refresh {
                session.refresh_identity()?;
                refresh = Instant::now() + Duration::from_millis(500);
            }
            match reader.receive::<Message>(Duration::from_millis(100)) {
                Err(e) if e.code == "timeout" => continue,
                Err(e) => return Err(e),
                Ok(Message::Accept { context: c }) if c == context => break,
                Ok(Message::Reject { code }) => {
                    session.terminate(Phase::Rejected);
                    return Err(Error::new(&code, "对端拒绝媒体申请"));
                }
                _ => return Err(Error::new("stale_generation", "批准不属于本次申请")),
            }
        }
        session.refresh_identity()?;
        entry.channel.send(&Message::Confirm {
            context: context.clone(),
        })?;
        context_matches(reader.receive(Duration::from_secs(5))?, &context, true)?;
        session.activate()?;
        Ok((session, reader))
    })();
    match result {
        Ok((session, reader)) => {
            if let Err(e) = service::install(&session, reader, &manager) {
                session.fail(&e);
                manager.revoke_session(&session.context.session_id);
            } else {
                service::maintain(session, manager);
            }
        }
        Err(e) => entry.finish(Some(&e)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tunnel_error(code: &str) -> oreach_tunnel::Error {
        oreach_tunnel::Error {
            code: code.into(),
            message: "dial failed".into(),
            transferred: 0,
        }
    }

    #[test]
    fn stream_v2_probe_falls_back_on_connection_refused_and_transient_errors() {
        for code in ["io", "timeout", "closed", "connection_refused"] {
            assert!(stream_v2_fallback(code), "expected fallback for {code}");
        }
        for code in ["unauthorized", "cancelled", "permission_denied"] {
            assert!(!stream_v2_fallback(code), "unexpected fallback for {code}");
        }
    }

    #[test]
    fn default_port_dial_error_distinguishes_timeout_from_unreachable() {
        let timeout = dial_error(tunnel_error("timeout"));
        assert_eq!(timeout.code, "tailnet_service_timeout");

        let refused = dial_error(tunnel_error("connection_refused"));
        assert_eq!(refused.code, "tailnet_service_unreachable");
        assert!(refused.message.contains("已打开辰夕易达并登录"));

        let closed = dial_error(tunnel_error("closed"));
        assert_eq!(closed.code, "tailnet_service_unreachable");

        let io = dial_error(tunnel_error("io"));
        assert_eq!(io.code, "tailnet_service_unreachable");

        let other = dial_error(tunnel_error("unauthorized"));
        assert_eq!(other.code, "unauthorized");
    }
}
