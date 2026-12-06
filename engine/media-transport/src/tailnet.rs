// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    error::{error, tunnel_error},
    ports::{address, TCP, UDP},
    route::RouteState,
    runtime::{Stop, IO_BUDGET, POLL},
    stream_epoch::StreamRouteEpoch,
    tcp_proxy,
};
use oreach_media_api::{MediaChannel, MediaErrorCode as Code, MediaResult, MediaRole};
use oreach_tunnel::{Listener, Node, Socket, TunnelEngine};
use std::{
    net::{IpAddr, SocketAddr},
    sync::Arc,
};

/// 只接受管理器批准的stable peer ID和其真实netmap地址，不接受远端dial目标。
#[derive(Clone)]
pub struct TailnetBinding {
    pub runtime: TunnelEngine,
    pub node: Node,
    pub peer_id: String,
    pub peer_ip: IpAddr,
    pub local_ip: IpAddr,
    /// 已由媒体协商确认的完整UDP载荷上限（含已协商profile的10/18字节媒体封套）。
    pub max_datagram_size: usize,
    /// 与本端授权会话共享，涵盖初始串流和随后切换的流代次。
    pub video: crate::TailnetVideoCounters,
}
impl TailnetBinding {
    pub(crate) fn validate(&self) -> MediaResult<()> {
        if !(266..=65507).contains(&self.max_datagram_size) {
            return Err(error(Code::InvalidInput, "Tailnet DATAGRAM上限无效"));
        }
        let snapshot = self.node.snapshot(1000).map_err(tunnel_error)?;
        if !snapshot.logged_in
            || !snapshot
                .local_addresses
                .iter()
                .any(|s| s.parse::<IpAddr>().ok() == Some(self.local_ip))
            || !snapshot.peers.iter().any(|p| {
                p.id == self.peer_id
                    && p.addresses
                        .iter()
                        .any(|s| s.parse::<IpAddr>().ok() == Some(self.peer_ip))
            })
        {
            return Err(error(
                Code::Unauthorized,
                "Tailnet地址不属于当前节点和批准peer",
            ));
        }
        Ok(())
    }
    pub(crate) fn dial(
        &self,
        channel: MediaChannel,
        state: &RouteState,
        stop: &Arc<Stop>,
    ) -> MediaResult<Socket> {
        state.check()?;
        let cancel = self.runtime.cancellation().map_err(tunnel_error)?;
        let interrupter = cancel.clone();
        let _hook = stop.hook(move || {
            let _ = interrupter.cancel();
        });
        self.node
            .dial(
                if channel.is_datagram() { "udp" } else { "tcp" },
                &self.peer_id,
                Some(&self.peer_ip.to_string()),
                address(&state.descriptor.endpoint, channel).port(),
                3000,
                Some(&cancel),
            )
            .map_err(tunnel_error)
    }
    pub(crate) fn allows(&self, from: &str) -> bool {
        from.parse::<SocketAddr>()
            .is_ok_and(|address| address.ip() == self.peer_ip)
    }
}
pub(crate) struct Prepared {
    pub tcp: Vec<(MediaChannel, Listener)>,
    pub udp: Vec<(MediaChannel, Socket)>,
}
pub(crate) fn prepare(state: Arc<RouteState>, binding: &TailnetBinding) -> MediaResult<Prepared> {
    binding.validate()?;
    let mut result = Prepared {
        tcp: Vec::new(),
        udp: Vec::new(),
    };
    for channel in UDP {
        state.check()?;
        let socket = if state.role == MediaRole::Host {
            binding
                .node
                .listen_udp(
                    Some(&binding.local_ip.to_string()),
                    address(&state.descriptor.endpoint, channel).port(),
                    250,
                )
                .map_err(tunnel_error)?
        } else {
            binding.dial(channel, &state, &state.stop)?
        };
        result.udp.push((channel, socket));
    }
    if state.role == MediaRole::Host {
        for channel in TCP {
            state.check()?;
            result.tcp.push((
                channel,
                binding
                    .node
                    .listen_tcp(
                        Some(&binding.local_ip.to_string()),
                        address(&state.descriptor.endpoint, channel).port(),
                        250,
                    )
                    .map_err(tunnel_error)?,
            ));
        }
    }
    Ok(result)
}
pub(crate) fn listen_host(
    state: Arc<RouteState>,
    epoch: Arc<StreamRouteEpoch>,
    listeners: Vec<(MediaChannel, Listener)>,
) -> MediaResult<()> {
    for (channel, listener) in listeners {
        let route = state.clone();
        let current = epoch.clone();
        epoch.jobs.spawn(&epoch.stop, move || {
            while current.check(&route).is_ok() {
                match listener.accept(POLL.as_millis() as u32, None) {
                    Ok(socket) => {
                        tcp_proxy::accept_tailnet(route.clone(), current.clone(), channel, socket)
                    }
                    Err(err) => {
                        let err = tunnel_error(err);
                        if err.code != Code::Timeout {
                            route.fail(err);
                            break;
                        }
                    }
                }
            }
        })?;
    }
    Ok(())
}
pub(crate) fn read(socket: &Socket, binding: &TailnetBinding) -> MediaResult<Option<Vec<u8>>> {
    let mut buffer = vec![0; 16384];
    let value = socket
        .read(&mut buffer, POLL.as_millis() as u32, None)
        .map_err(tunnel_error)?;
    if !binding.allows(&value.from) {
        return Err(error(Code::Unauthorized, "TCP来源不属于批准Tailnet peer"));
    }
    if value.count == 0 {
        Ok(None)
    } else {
        buffer.truncate(value.count);
        Ok(Some(buffer))
    }
}
pub(crate) fn header(
    socket: &Socket,
    binding: &TailnetBinding,
    profile: oreach_media_api::StreamControlProfile,
) -> MediaResult<(control::StreamTcpHeader, Vec<u8>)> {
    control::read_header_for(profile, || read(socket, binding))
}
pub(crate) fn write_all(socket: &Socket, bytes: &[u8]) -> MediaResult<()> {
    let start = std::time::Instant::now();
    let mut offset = 0;
    while offset < bytes.len() {
        if start.elapsed() >= IO_BUDGET {
            return Err(error(Code::Timeout, "tsnet写入超时"));
        }
        match socket.write(&bytes[offset..], None, POLL.as_millis() as u32, None) {
            Ok(0) => return Err(error(Code::TransportClosed, "tsnet TCP写入零字节")),
            Ok(n) => offset += n,
            Err(err) => {
                // tsnet错误返回已经发送的字节数；重试只发送剩余部分。
                offset += err.transferred;
                let err = tunnel_error(err);
                if err.code != Code::Timeout {
                    return Err(err);
                }
            }
        }
    }
    Ok(())
}
pub(crate) fn finish(socket: &Socket) -> MediaResult<()> {
    // 路由/连接取消已挂接socket.close，能唤醒与write共享的排队等待。
    socket
        .shutdown_write(IO_BUDGET.as_millis() as u32, None)
        .map_err(tunnel_error)
}
