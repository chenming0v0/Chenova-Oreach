// SPDX-License-Identifier: AGPL-3.0-or-later

//! UDP 广播发现：每 2 秒向 255.255.255.255:47832 发 beacon，
//! 收到 beacon 的设备回单播 BEACON_ACK。

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use ornova::codec::Packet;
use ornova::types::MsgType;
use serde::{Deserialize, Serialize};
use tokio::net::UdpSocket;

use crate::{DeviceEntry, MiniBackend};

/// 发现端口（DECISIONS §4）。
pub const BEACON_PORT: u16 = 47832;
/// beacon 广播间隔。
pub const BEACON_INTERVAL: Duration = Duration::from_secs(2);
/// 单次接收缓冲上限。
const MAX_DATAGRAM: usize = 2048;

/// beacon / ACK 的 JSON 载荷。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct BeaconPayload {
    pub name: String,
    pub fp: String,
    pub port: u16,
}

/// beacon 收发服务。
pub struct BeaconService {
    socket: Arc<UdpSocket>,
    backend: Arc<MiniBackend>,
}

impl BeaconService {
    pub async fn bind(backend: Arc<MiniBackend>) -> std::io::Result<Self> {
        let socket = UdpSocket::bind(("0.0.0.0", BEACON_PORT)).await?;
        socket.set_broadcast(true)?;
        Ok(Self {
            socket: Arc::new(socket),
            backend,
        })
    }

    /// 主循环：广播 + 收包处理。
    pub async fn run(self) {
        let mut interval = tokio::time::interval(BEACON_INTERVAL);
        let mut buffer = vec![0u8; MAX_DATAGRAM];
        loop {
            tokio::select! {
                _ = interval.tick() => {
                    let packet = self.backend.packet(MsgType::DiscoveryBeacon);
                    let target = SocketAddr::from(([255, 255, 255, 255], BEACON_PORT));
                    let _ = self.socket.send_to(&packet, target).await;
                }
                received = self.socket.recv_from(&mut buffer) => {
                    if let Ok((len, from)) = received {
                        self.handle(&buffer[..len], from).await;
                    }
                }
            }
        }
    }

    async fn handle(&self, data: &[u8], from: SocketAddr) {
        let Ok(packet) = Packet::from_bytes(data) else {
            return;
        };
        if packet.header.msg_type != MsgType::DiscoveryBeacon
            && packet.header.msg_type != MsgType::DiscoveryAck
        {
            return;
        }
        let Ok(payload) = serde_json::from_slice::<BeaconPayload>(&packet.payload) else {
            return;
        };
        self.backend.upsert(DeviceEntry {
            fingerprint: payload.fp,
            name: payload.name,
            session_port: payload.port,
            addr: from,
            last_seen: Instant::now(),
        });
        if packet.header.msg_type == MsgType::DiscoveryBeacon {
            let ack = self.backend.packet(MsgType::DiscoveryAck);
            let _ = self.socket.send_to(&ack, from).await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn beacon_payload_json_roundtrip() {
        let payload = BeaconPayload {
            name: "辰林的工作站".to_string(),
            fp: "0123456789abcdef".to_string(),
            port: 47833,
        };
        let encoded = serde_json::to_vec(&payload).unwrap();
        let decoded: BeaconPayload = serde_json::from_slice(&encoded).unwrap();
        assert_eq!(payload, decoded);
    }
}
