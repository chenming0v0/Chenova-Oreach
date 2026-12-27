// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    error::{error, io_error, ornova_error, tunnel_error, would_block},
    limits::index,
    ports::{address, UDP},
    route::{RouteState, Transport},
    runtime::{lock, POLL},
    stream_epoch::StreamRouteEpoch,
};
use oreach_media_api::{MediaChannel, MediaErrorCode as Code, MediaResult, MediaRole};
use std::{
    net::{SocketAddr, UdpSocket},
    sync::{atomic::Ordering, Arc, Mutex},
};

struct Network {
    socket: oreach_tunnel::Socket,
    peer: Mutex<Option<String>>,
}
fn lost_local_datagram(error: &std::io::Error) -> bool {
    // Sunshine 在 RTSP 建流时才绑定 UDP 端口。对此前数据报返回的 ICMP 不结束会话。
    would_block(error)
        || matches!(
            error.kind(),
            std::io::ErrorKind::ConnectionReset | std::io::ErrorKind::ConnectionRefused
        )
}

pub(crate) fn start(
    state: Arc<RouteState>,
    epoch: Arc<StreamRouteEpoch>,
    local: Vec<(MediaChannel, Arc<UdpSocket>)>,
    network: Option<Vec<(MediaChannel, oreach_tunnel::Socket)>>,
) -> MediaResult<()> {
    let mut network = network.unwrap_or_default();
    for (channel, socket) in local {
        let net = network.iter().position(|(c, _)| *c == channel).map(|i| {
            let (_, socket) = network.swap_remove(i);
            Arc::new(Network {
                socket,
                peer: Mutex::new(None),
            })
        });
        start_channel(state.clone(), epoch.clone(), channel, socket, net)?;
    }
    Ok(())
}
fn start_channel(
    state: Arc<RouteState>,
    epoch: Arc<StreamRouteEpoch>,
    channel: MediaChannel,
    socket: Arc<UdpSocket>,
    network: Option<Arc<Network>>,
) -> MediaResult<()> {
    let mapping = Arc::new(Mutex::new(None::<SocketAddr>));
    let route = state.clone();
    let incoming_socket = socket.clone();
    let source = mapping.clone();
    let current = epoch.clone();
    epoch.jobs.spawn(&epoch.stop, move || {
        let mut buffer = vec![0u8; 65536];
        while current.check(&route).is_ok() {
            match incoming_socket.recv_from(&mut buffer) {
                Ok((len, from)) => {
                    if current.check(&route).is_err() {
                        break;
                    }
                    if route.role == MediaRole::Client {
                        let own_endpoint = UDP
                            .iter()
                            .any(|&c| address(&route.descriptor.endpoint, c) == from);
                        if !from.ip().is_loopback() || own_endpoint {
                            continue;
                        }
                        let mut learned = lock(&source);
                        // 首个合法源在当前 epoch 内固定；join 后才允许下一轮重学。
                        if learned.is_some_and(|old| old != from) {
                            continue;
                        }
                        *learned = Some(from);
                    }
                    if route.check_payload(channel, len) {
                        current.outgoing[index(channel)]
                            .push(buffer[..len].to_vec(), &route.counters);
                    }
                }
                Err(err) if lost_local_datagram(&err) => {}
                Err(err) => {
                    route.fail(io_error(err));
                    break;
                }
            }
        }
        *lock(&source) = None;
    })?;
    let route = state.clone();
    let current = epoch.clone();
    epoch.jobs.spawn(&epoch.stop, move || {
        let queue = &current.incoming[index(channel)];
        while let Some(packet) = queue.pop(&current.stop, &route.counters) {
            if current.check(&route).is_err() {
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
                queue.delivery_dropped(&route.counters);
                continue;
            };
            match result {
                Ok(n) if n == packet.bytes.len() => {
                    queue.forwarded(&route.counters);
                }
                Err(err) if lost_local_datagram(&err) => {
                    queue.delivery_dropped(&route.counters);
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
        let current = epoch.clone();
        epoch.jobs.spawn(&epoch.stop, move || {
            let Transport::Tailnet(binding) = &*route.transport else {
                unreachable!()
            };
            let mut buffer = vec![0u8; 65536];
            let mut next_stats = std::time::Instant::now();
            while current.check(&route).is_ok() {
                // 每秒查询一次 socket 自身计数，覆盖进入应用转发队列之前的丢包。
                let now = std::time::Instant::now();
                if channel == MediaChannel::Video && now >= next_stats {
                    if let Ok(stats) = net.socket.udp_statistics() {
                        binding
                            .video
                            .receive_buffer_bytes
                            .store(stats.receive_buffer_bytes, Ordering::Relaxed);
                        binding
                            .video
                            .receive_dropped
                            .store(stats.receive_dropped, Ordering::Relaxed);
                    }
                    next_stats = now + std::time::Duration::from_secs(1);
                }
                match net.socket.read(&mut buffer, POLL.as_millis() as u32, None) {
                    Ok(read) => {
                        if !binding.allows(&read.from) {
                            continue;
                        }
                        let Ok(packet) = control::decode_packet(&buffer[..read.count]) else {
                            continue;
                        };
                        if packet.id != route.descriptor.context.wire_media_id
                            || packet.channel != channel
                            || packet.profile != route.stream.profile
                            || packet.revision != current.key.revision
                            || current.check(&route).is_err()
                        {
                            continue;
                        }
                        let mut peer = lock(&net.peer);
                        if peer.as_ref().is_some_and(|old| old != &read.from) {
                            continue;
                        }
                        *peer = Some(read.from);
                        drop(peer);
                        route.incoming(&current, channel, packet.payload);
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
    let current = epoch.clone();
    epoch.jobs.spawn(&epoch.stop, move || {
        let queue = &current.outgoing[index(channel)];
        while let Some(packet) = queue.pop(&current.stop, &route.counters) {
            if current.check(&route).is_err() { break; }
            if !queue.still_fresh(&packet, &route.counters) { continue; }
            // 队列归 current 独占；使用创建时的 key，绝不查询最新 epoch 改标旧包。
            let bytes = control::encode_packet(
                current.key.context.wire_media_id, channel, route.stream.profile,
                packet.revision, &packet.bytes,
            );
            let result = match &*route.transport {
                Transport::Quic(quic) => quic.session.send_datagram(&bytes).map_err(ornova_error),
                Transport::Tailnet(_) => {
                    let net = network.as_ref().expect("Tailnet准备了三路socket");
                    let peer = lock(&net.peer).clone();
                    if route.role == MediaRole::Host && peer.is_none() {
                        queue.delivery_dropped(&route.counters); continue;
                    }
                    let target = if route.role == MediaRole::Host { peer.as_deref() } else { None };
                    net.socket.write(&bytes, target, POLL.as_millis() as u32, None).map_err(tunnel_error)
                        .and_then(|n| if n == bytes.len() { Ok(()) } else { Err(error(Code::Io, "tsnet UDP未完整发送")) })
                }
            };
            match result {
                Ok(()) => queue.forwarded(&route.counters),
                Err(err) if matches!(err.code, Code::QueueFull | Code::Timeout) => { queue.delivery_dropped(&route.counters); }
                Err(err) if err.code == Code::MtuUnsupported => {
                    route.counters.oversize[index(channel)].fetch_add(1, Ordering::Relaxed);
                    // PMTU会在连接期间收缩，错误必须区分当前值与建路时的计划值。
                    let current = match &*route.transport {
                        Transport::Quic(quic) => quic.session.max_datagram_size().ok(),
                        Transport::Tailnet(binding) => Some(binding.max_datagram_size),
                    }.map(|n| n.to_string()).unwrap_or_else(|| "unavailable".into());
                    route.fail(error(Code::MtuUnsupported, format!("channel={} captured_udp={} envelope={} max_datagram={} planned_max_datagram={}，实际路径拒绝发送",
                        channel.wire_id(), packet.bytes.len(), crate::limits::envelope_bytes(route.stream.profile), current, route.mtu.max_datagram_size))); break;
                }
                Err(err) => { route.fail(err); break; }
            }
        }
    })
}
