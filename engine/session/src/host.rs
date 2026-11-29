// SPDX-License-Identifier: AGPL-3.0-or-later
//! 被控端会话：监听 UDP，应答握手并回显加密数据（M1.5 连通性验证）。

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use mofo_tunnel::PacketIo;
use ornova::codec::payload::decode_bye;
use ornova::codec::Packet;
use ornova::crypto::{IdentityKey, SessionKeys};
use ornova::handshake::{HandshakeSession, Role};
use ornova::types::{ByeReason, MsgType, PacketHeader};
use tokio::task::JoinHandle;

use crate::error::SessionError;
use crate::MAX_DATAGRAM;

enum HostPeer {
    Handshaking(HandshakeSession),
    Established {
        keys: SessionKeys,
        send_seq: u64,
        /// 最后一次发送的 KX_CONFIRM，用于对端重传 KX 时幂等重发。
        last_kx_confirm: Option<Vec<u8>>,
        last_seen: Instant,
    },
}

/// 运行中的被控端会话监听器。
pub struct HostHandle {
    local_addr: SocketAddr,
    shutdown: Arc<AtomicBool>,
    established: Arc<AtomicUsize>,
    task: JoinHandle<()>,
}

impl HostHandle {
    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    /// 已建立的加密会话数。
    pub fn established_count(&self) -> usize {
        self.established.load(Ordering::Relaxed)
    }

    /// 停止监听（幂等）。
    pub fn stop(&self) {
        self.shutdown.store(true, Ordering::Relaxed);
        self.task.abort();
    }
}

/// 被控端会话服务。
pub struct HostSession;

impl HostSession {
    /// 在给定数据通道上启动监听任务。
    pub fn start(
        io: Arc<dyn PacketIo>,
        identity: Arc<IdentityKey>,
    ) -> Result<HostHandle, SessionError> {
        let local_addr = io.local_addr()?;
        let shutdown = Arc::new(AtomicBool::new(false));
        let established = Arc::new(AtomicUsize::new(0));

        let task = tokio::spawn(run_loop(
            io,
            identity,
            shutdown.clone(),
            established.clone(),
        ));

        Ok(HostHandle {
            local_addr,
            shutdown,
            established,
            task,
        })
    }
}

async fn run_loop(
    io: Arc<dyn PacketIo>,
    identity: Arc<IdentityKey>,
    shutdown: Arc<AtomicBool>,
    established: Arc<AtomicUsize>,
) {
    let mut peers: HashMap<SocketAddr, HostPeer> = HashMap::new();
    let mut buffer = vec![0u8; MAX_DATAGRAM];
    let mut last_gc = Instant::now();

    while !shutdown.load(Ordering::Relaxed) {
        if last_gc.elapsed() > Duration::from_secs(30) {
            peers.retain(|_, peer| match peer {
                HostPeer::Established { last_seen, .. } => {
                    last_seen.elapsed() < Duration::from_secs(600)
                }
                HostPeer::Handshaking(_) => true,
            });
            last_gc = Instant::now();
        }
        let received =
            tokio::time::timeout(Duration::from_millis(250), io.recv_from(&mut buffer)).await;
        let Ok(Ok((len, from))) = received else {
            continue;
        };
        let Ok(packet) = Packet::from_bytes(&buffer[..len]) else {
            continue;
        };

        match packet.header.msg_type {
            MsgType::Hello => {
                let peer = peers.entry(from).or_insert_with(|| {
                    HostPeer::Handshaking(HandshakeSession::new(
                        Role::Responder,
                        Arc::clone(&identity),
                        ephemeral_id(),
                    ))
                });
                if let HostPeer::Handshaking(handshake) = peer {
                    if let Ok(Some(reply)) = handshake.on_packet(&packet) {
                        let _ = io.send_to(&reply.to_bytes(), from).await;
                    }
                }
            }
            MsgType::Kx => {
                if let Some(HostPeer::Established {
                    last_kx_confirm,
                    last_seen,
                    ..
                }) = peers.get_mut(&from)
                {
                    *last_seen = Instant::now();
                    if let Some(confirm) = last_kx_confirm {
                        let _ = io.send_to(confirm, from).await;
                    }
                    continue;
                }
                let Some(peer) = peers.remove(&from) else {
                    continue;
                };
                if let HostPeer::Handshaking(mut handshake) = peer {
                    let mut reply_bytes = None;
                    if let Ok(Some(reply)) = handshake.on_packet(&packet) {
                        let bytes = reply.to_bytes();
                        let _ = io.send_to(&bytes, from).await;
                        reply_bytes = Some(bytes);
                    }
                    if handshake.state().is_established() {
                        if let Ok((keys, _fingerprint)) = handshake.into_session() {
                            established.fetch_add(1, Ordering::Relaxed);
                            peers.insert(
                                from,
                                HostPeer::Established {
                                    keys,
                                    send_seq: 0,
                                    last_kx_confirm: reply_bytes,
                                    last_seen: Instant::now(),
                                },
                            );
                        }
                    } else if !handshake.state().is_failed() {
                        peers.insert(from, HostPeer::Handshaking(handshake));
                    }
                }
            }
            MsgType::Data => {
                let Some(HostPeer::Established {
                    keys,
                    send_seq,
                    last_seen,
                    ..
                }) = peers.get_mut(&from)
                else {
                    continue;
                };
                *last_seen = Instant::now();
                let header = packet.header.to_bytes();
                let counter = packet.header.seq as u64;
                let Ok(plaintext) = keys.open(counter, &header, &packet.payload) else {
                    continue;
                };
                // 连通性验证：原样回显明文（M2 换成流媒体控制通道）。
                if let Ok(reply) = seal_data(keys, send_seq, &plaintext) {
                    let _ = io.send_to(&reply, from).await;
                }
            }
            MsgType::Heartbeat => {
                if let Ok(reply) = Packet::new(MsgType::Heartbeat, packet.header.seq, Vec::new()) {
                    let _ = io.send_to(&reply.to_bytes(), from).await;
                }
            }
            MsgType::Bye => {
                if let Ok(bye) = decode_bye(&packet.payload) {
                    if bye.reason == ByeReason::Shutdown {
                        peers.remove(&from);
                    }
                }
            }
            _ => {}
        }
    }
}

/// 构造并加密一个 DATA 报文。
pub(crate) fn seal_data(
    keys: &SessionKeys,
    send_seq: &mut u64,
    plaintext: &[u8],
) -> Result<Vec<u8>, SessionError> {
    let ciphertext_len = plaintext.len() + 16;
    let seq = *send_seq;
    *send_seq = send_seq.wrapping_add(1);
    let header = PacketHeader::new(MsgType::Data, ciphertext_len, seq as u32)?;
    let header_bytes = header.to_bytes();
    let sealed = keys.seal(seq, &header_bytes, plaintext)?;
    Ok(Packet {
        header,
        payload: sealed,
    }
    .to_bytes())
}

fn ephemeral_id() -> u32 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.subsec_nanos())
        .unwrap_or(0)
        ^ std::process::id()
}
