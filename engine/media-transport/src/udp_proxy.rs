// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    error::{error, io_error, ornova_error, tunnel_error, would_block},
    limits::index,
    ports::{address, UDP},
    route::{RouteState, Transport},
    runtime::{lock, Hook, POLL},
};
use oreach_media_api::{MediaChannel, MediaErrorCode as Code, MediaResult, MediaRole};
use std::{
    net::{SocketAddr, UdpSocket},
    sync::{atomic::Ordering, Arc, Mutex},
};

struct Network {
    socket: oreach_tunnel::Socket,
    peer: Mutex<Option<String>>,
    _close: Hook,
}
pub(crate) fn start(
    state: Arc<RouteState>,
    mut local: Vec<(MediaChannel, UdpSocket)>,
    network: Option<Vec<(MediaChannel, oreach_tunnel::Socket)>>,
) -> MediaResult<()> {
    if state.role == MediaRole::Host {
        for channel in UDP {
            state.check()?;
            let socket = UdpSocket::bind(SocketAddr::new(state.descriptor.endpoint.address, 0))
                .map_err(io_error)?;
            socket
                .connect(address(&state.descriptor.endpoint, channel))
                .map_err(io_error)?;
            socket.set_read_timeout(Some(POLL)).map_err(io_error)?;
            socket.set_write_timeout(Some(POLL)).map_err(io_error)?;
            local.push((channel, socket));
        }
    }
    let mut network = network.unwrap_or_default();
    for (channel, socket) in local {
        let net = network.iter().position(|(c, _)| *c == channel).map(|i| {
            let (_, socket) = network.swap_remove(i);
            let closer = socket.clone();
            let hook = state.stop.hook(move || {
                let _ = closer.close();
            });
            Arc::new(Network {
                socket,
                peer: Mutex::new(None),
                _close: hook,
            })
        });
        start_channel(state.clone(), channel, socket, net)?;
    }
    Ok(())
}
fn start_channel(
    state: Arc<RouteState>,
    channel: MediaChannel,
    socket: UdpSocket,
    network: Option<Arc<Network>>,
) -> MediaResult<()> {
    let socket = Arc::new(socket);
    let mapping = Arc::new(Mutex::new(None::<SocketAddr>));
    let route = state.clone();
    let incoming_socket = socket.clone();
    let source = mapping.clone();
    state.jobs.spawn(&state.stop, move || {
        let mut buffer = vec![0u8; 65536];
        while route.check().is_ok() {
            match incoming_socket.recv_from(&mut buffer) {
                Ok((len, from)) => {
                    if route.role == MediaRole::Client {
                        let own_endpoint = UDP
                            .iter()
                            .any(|&c| address(&route.descriptor.endpoint, c) == from);
                        if !from.ip().is_loopback() || own_endpoint {
                            continue;
                        }
                        let mut learned = lock(&source);
                        // 首个合法源在当前媒体会话内固定；其他来源不能抢占回包映射。
                        if learned.is_some_and(|old| old != from) {
                            continue;
                        }
                        *learned = Some(from);
                    }
                    if route.check_payload(channel, len) {
                        route.outgoing[index(channel)]
                            .push(buffer[..len].to_vec(), &route.counters);
                    }
                }
                Err(err) if would_block(&err) => {}
                Err(err) => {
                    route.fail(io_error(err));
                    break;
                }
            }
        }
        *lock(&source) = None;
    })?;
    let route = state.clone();
    state.jobs.spawn(&state.stop, move || {
        let queue = &route.incoming[index(channel)];
        while let Some(packet) = queue.pop(&route.stop, &route.counters) {
            if route.check().is_err() {
                break;
            }
            if !queue.still_fresh(&packet, &route.counters) {
                continue;
            }
            let result = if route.role == MediaRole::Host {
                socket.send(&packet.bytes)
            } else if let Some(target) = *lock(&mapping) {
                socket.send_to(&packet.bytes, target)
            } else {
                route.counters.dropped[index(channel)].fetch_add(1, Ordering::Relaxed);
                continue;
            };
            match result {
                Ok(n) if n == packet.bytes.len() => {
                    route.counters.forwarded[index(channel)].fetch_add(1, Ordering::Relaxed);
                }
                Err(err) if would_block(&err) => {
                    route.counters.dropped[index(channel)].fetch_add(1, Ordering::Relaxed);
                }
                Err(err) => {
                    route.fail(io_error(err));
                    break;
                }
                _ => {
                    route.fail(error(Code::Io, "本地UDP未完整发送"));
                    break;
                }
            }
        }
        *lock(&mapping) = None;
    })?;
    if let Some(net) = network.clone() {
        let route = state.clone();
        state.jobs.spawn(&state.stop, move || {
            let Transport::Tailnet(binding) = &*route.transport else {
                unreachable!()
            };
            let mut buffer = vec![0u8; 65536];
            while route.check().is_ok() {
                match net.socket.read(&mut buffer, POLL.as_millis() as u32, None) {
                    Ok(read) => {
                        if !binding.allows(&read.from) {
                            continue;
                        }
                        let Ok((id, received_channel, bytes)) =
                            control::decode_datagram(&buffer[..read.count])
                        else {
                            continue;
                        };
                        if id != route.descriptor.context.wire_media_id
                            || received_channel != channel
                        {
                            continue;
                        }
                        let mut peer = lock(&net.peer);
                        if peer.as_ref().is_some_and(|old| old != &read.from) {
                            continue;
                        }
                        *peer = Some(read.from);
                        drop(peer);
                        route.incoming(channel, bytes);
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
            *lock(&net.peer) = None;
        })?;
    }
    let route = state.clone();
    state.jobs.spawn(&state.stop, move || {
        let queue = &route.outgoing[index(channel)];
        while let Some(packet) = queue.pop(&route.stop, &route.counters) {
            if route.check().is_err() { break; }
            if !queue.still_fresh(&packet, &route.counters) { continue; }
            let bytes = control::encode_datagram(route.descriptor.context.wire_media_id, channel, &packet.bytes);
            let result = match &*route.transport {
                Transport::Quic(quic) => quic.session.send_datagram(&bytes).map_err(ornova_error),
                Transport::Tailnet(_) => {
                    let net = network.as_ref().expect("Tailnet准备了三路socket");
                    let peer = lock(&net.peer).clone();
                    if route.role == MediaRole::Host && peer.is_none() {
                        route.counters.dropped[index(channel)].fetch_add(1, Ordering::Relaxed); continue;
                    }
                    let target = if route.role == MediaRole::Host { peer.as_deref() } else { None };
                    net.socket.write(&bytes, target, POLL.as_millis() as u32, None).map_err(tunnel_error)
                        .and_then(|n| if n == bytes.len() { Ok(()) } else { Err(error(Code::Io, "tsnet UDP未完整发送")) })
                }
            };
            match result {
                Ok(()) => { route.counters.forwarded[index(channel)].fetch_add(1, Ordering::Relaxed); }
                Err(err) if matches!(err.code, Code::QueueFull | Code::Timeout) => { route.counters.dropped[index(channel)].fetch_add(1, Ordering::Relaxed); }
                Err(err) if err.code == Code::MtuUnsupported => {
                    route.counters.oversize[index(channel)].fetch_add(1, Ordering::Relaxed);
                    // PMTU会在连接期间收缩，错误必须区分当前值与建路时的计划值。
                    let current = match &*route.transport {
                        Transport::Quic(quic) => quic.session.max_datagram_size().ok(),
                        Transport::Tailnet(binding) => Some(binding.max_datagram_size),
                    }.map(|n| n.to_string()).unwrap_or_else(|| "unavailable".into());
                    route.fail(error(Code::MtuUnsupported, format!("channel={} captured_udp={} envelope=10 max_datagram={} planned_max_datagram={}，实际路径拒绝发送",
                        channel.wire_id(), packet.bytes.len(), current, route.mtu.max_datagram_size))); break;
                }
                Err(err) => { route.fail(err); break; }
            }
        }
    })
}
