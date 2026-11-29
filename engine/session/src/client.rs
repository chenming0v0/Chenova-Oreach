// SPDX-License-Identifier: AGPL-3.0-or-later
//! 控制端会话：驱动握手、发送加密数据、接收对端数据。

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use mofo_tunnel::PacketIo;
use ornova::codec::payload::{decode_bye, encode_bye};
use ornova::codec::Packet;
use ornova::crypto::{IdentityKey, SessionKeys};
use ornova::handshake::{HandshakeSession, Role};
use ornova::types::{ByePayload, ByeReason, MsgType};

use crate::error::SessionError;
use crate::host::seal_data;
use crate::{fingerprint_hex, MAX_DATAGRAM};

/// 已建立的客户端会话。
pub struct ClientSession {
    io: Arc<dyn PacketIo>,
    peer: SocketAddr,
    keys: SessionKeys,
    send_seq: u64,
    peer_fingerprint: String,
}

impl ClientSession {
    /// 建立到对端的加密会话。
    pub async fn connect(
        io: Arc<dyn PacketIo>,
        peer: SocketAddr,
        identity: Arc<IdentityKey>,
        expected_fingerprint: Option<&str>,
        timeout: Duration,
    ) -> Result<Self, SessionError> {
        let mut handshake = HandshakeSession::new(Role::Initiator, identity, ephemeral_id());
        let hello = handshake.start()?.ok_or(SessionError::NotEstablished)?;
        io.send_to(&hello.to_bytes(), peer).await?;

        let deadline = Instant::now() + timeout;
        let mut buffer = vec![0u8; MAX_DATAGRAM];

        while !handshake.state().is_established() {
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(SessionError::HandshakeTimeout);
            }
            let step = remaining.min(ornova::consts::STEP_TIMEOUT);
            match tokio::time::timeout(step, io.recv_from(&mut buffer)).await {
                Err(_) => {
                    let Some(retry) = handshake.on_timeout()? else {
                        return Err(SessionError::HandshakeTimeout);
                    };
                    io.send_to(&retry.to_bytes(), peer).await?;
                }
                Ok(Err(error)) => return Err(error.into()),
                Ok(Ok((len, from))) => {
                    if from != peer {
                        continue;
                    }
                    let packet = Packet::from_bytes(&buffer[..len])?;
                    if let Some(reply) = handshake.on_packet(&packet)? {
                        io.send_to(&reply.to_bytes(), peer).await?;
                    }
                }
            }
        }

        let fingerprint = handshake
            .peer_fingerprint()
            .ok_or(SessionError::NotEstablished)?;
        let actual = fingerprint_hex(&fingerprint);
        if let Some(expected) = expected_fingerprint {
            if expected != actual {
                let bye = Packet::new(
                    MsgType::Bye,
                    0,
                    encode_bye(&ByePayload {
                        reason: ByeReason::FingerprintMismatch,
                    }),
                )?;
                let _ = io.send_to(&bye.to_bytes(), peer).await;
                return Err(SessionError::FingerprintMismatch {
                    expected: expected.to_string(),
                    actual,
                });
            }
        }
        let (keys, _) = handshake.into_session()?;
        Ok(Self {
            io,
            peer,
            keys,
            send_seq: 0,
            peer_fingerprint: actual,
        })
    }

    pub fn peer_fingerprint(&self) -> &str {
        &self.peer_fingerprint
    }

    /// 发送一条加密 DATA。
    pub async fn send(&mut self, data: &[u8]) -> Result<(), SessionError> {
        let packet = seal_data(&self.keys, &mut self.send_seq, data)?;
        self.io.send_to(&packet, self.peer).await?;
        Ok(())
    }

    /// 发送一次心跳（仅控制端发起，被控端回复）。
    pub async fn send_heartbeat(&mut self) -> Result<(), SessionError> {
        let packet = Packet::new(MsgType::Heartbeat, self.send_seq as u32, Vec::new())?;
        self.send_seq = self.send_seq.wrapping_add(1);
        self.io.send_to(&packet.to_bytes(), self.peer).await?;
        Ok(())
    }

    /// 等待一条加密 DATA；心跳自动应答，其他报文忽略。
    pub async fn recv(&mut self, timeout: Duration) -> Result<Vec<u8>, SessionError> {
        let deadline = Instant::now() + timeout;
        let mut buffer = vec![0u8; MAX_DATAGRAM];
        loop {
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(SessionError::HandshakeTimeout);
            }
            let Ok(Ok((len, from))) =
                tokio::time::timeout(remaining, self.io.recv_from(&mut buffer)).await
            else {
                return Err(SessionError::HandshakeTimeout);
            };
            if from != self.peer {
                continue;
            }
            let Ok(packet) = Packet::from_bytes(&buffer[..len]) else {
                continue;
            };
            match packet.header.msg_type {
                MsgType::Data => {
                    let header = packet.header.to_bytes();
                    return self
                        .keys
                        .open(packet.header.seq as u64, &header, &packet.payload)
                        .map_err(SessionError::from);
                }
                // 心跳只由被控端回复；控制端收到后不回应，避免双向风暴。
                MsgType::Heartbeat => {}
                MsgType::Bye => {
                    if let Ok(bye) = decode_bye(&packet.payload) {
                        let _ = bye.reason;
                    }
                    return Err(SessionError::Closed);
                }
                _ => {}
            }
        }
    }

    /// 主动关闭会话。
    pub async fn close(&mut self) -> Result<(), SessionError> {
        let bye = Packet::new(
            MsgType::Bye,
            self.send_seq as u32,
            encode_bye(&ByePayload {
                reason: ByeReason::Shutdown,
            }),
        )?;
        self.send_seq = self.send_seq.wrapping_add(1);
        self.io.send_to(&bye.to_bytes(), self.peer).await?;
        Ok(())
    }
}

fn ephemeral_id() -> u32 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.subsec_nanos())
        .unwrap_or(0)
        ^ std::process::id()
}
