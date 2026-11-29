// SPDX-License-Identifier: AGPL-3.0-or-later

//! 隧道抽象：直连（Ornova 打洞/局域网）与 Tailnet 承载两种路径共用同一 trait。
//!
//! - Windows：feature `tailscale` 打开时可用官方 tailscale crate（0.7.1，进程内 tsnet 级嵌入）；
//! - Android：官方不支持，走 Ornova 直连，不启用该 feature。

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::Arc;

use async_trait::async_trait;
use parking_lot::RwLock;
use thiserror::Error;

#[cfg(feature = "tailscale")]
pub mod tailscale;

/// 隧道错误。
#[derive(Debug, Error)]
pub enum TunnelError {
    #[error("对端未注册: {0}")]
    PeerNotFound(String),
    #[error("隧道启动失败: {0}")]
    StartFailed(String),
    #[error("隧道 I/O 失败: {0}")]
    Io(String),
    #[error("当前构建不支持该隧道类型: {0}")]
    Unsupported(String),
}

/// 数据面报文通道：直连（系统 UDP）与 Tailnet（用户态 netstack）共用。
#[async_trait]
pub trait PacketIo: Send + Sync {
    /// 本端绑定地址。
    fn local_addr(&self) -> Result<SocketAddr, TunnelError>;
    /// 发送一个数据报，返回发送字节数。
    async fn send_to(&self, buf: &[u8], addr: SocketAddr) -> Result<usize, TunnelError>;
    /// 接收一个数据报，返回（字节数，来源地址）。
    async fn recv_from(&self, buf: &mut [u8]) -> Result<(usize, SocketAddr), TunnelError>;
}

/// 系统 UDP 实现（直连 / 局域网路径）。
pub struct TokioPacketIo {
    socket: Arc<tokio::net::UdpSocket>,
}

impl TokioPacketIo {
    /// 绑定本机 UDP 端口。
    pub async fn bind(addr: SocketAddr) -> Result<Self, TunnelError> {
        let socket = tokio::net::UdpSocket::bind(addr)
            .await
            .map_err(|error| TunnelError::Io(format!("UDP 绑定 {addr} 失败: {error}")))?;
        Ok(Self {
            socket: Arc::new(socket),
        })
    }

    /// 复用已绑定的 socket。
    pub fn from_socket(socket: Arc<tokio::net::UdpSocket>) -> Self {
        Self { socket }
    }

    /// 获取内部 socket（会话层需要克隆 Arc 时使用）。
    pub fn socket(&self) -> Arc<tokio::net::UdpSocket> {
        self.socket.clone()
    }
}

#[async_trait]
impl PacketIo for TokioPacketIo {
    fn local_addr(&self) -> Result<SocketAddr, TunnelError> {
        self.socket
            .local_addr()
            .map_err(|error| TunnelError::Io(format!("读取本地 UDP 地址失败: {error}")))
    }

    async fn send_to(&self, buf: &[u8], addr: SocketAddr) -> Result<usize, TunnelError> {
        self.socket
            .send_to(buf, addr)
            .await
            .map_err(|error| TunnelError::Io(format!("UDP 发送到 {addr} 失败: {error}")))
    }

    async fn recv_from(&self, buf: &mut [u8]) -> Result<(usize, SocketAddr), TunnelError> {
        self.socket
            .recv_from(buf)
            .await
            .map_err(|error| TunnelError::Io(format!("UDP 接收失败: {error}")))
    }
}

/// 隧道抽象：对上只暴露本端/对端 UDP 端点。
#[async_trait]
pub trait Tunnel: Send + Sync {
    /// 启动隧道，返回本端可用于会话的 UDP 端点。
    async fn start(&self, listen_port: u16) -> Result<SocketAddr, TunnelError>;
    /// 解析对端 UDP 端点（打洞结果 / tailnet 直拨地址 / beacon 来源）。
    async fn peer_endpoint(&self, fingerprint: &str) -> Result<SocketAddr, TunnelError>;
    async fn stop(&self) -> Result<(), TunnelError>;
}

/// 隧道类型。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TunnelKind {
    /// 局域网 / 打洞直连（v0 默认）
    Direct,
    /// Tailnet 承载（仅 Windows + feature `tailscale`）
    Tailnet,
}

/// 直连隧道：不做任何封包，只维护对端端点表。
pub struct NullTunnel {
    peers: RwLock<HashMap<String, SocketAddr>>,
}

impl Default for NullTunnel {
    fn default() -> Self {
        Self::new()
    }
}

impl NullTunnel {
    pub fn new() -> Self {
        Self {
            peers: RwLock::new(HashMap::new()),
        }
    }

    /// 登记对端端点（beacon ACK / 打洞成功后调用）。
    pub fn register_peer(&self, fingerprint: impl Into<String>, addr: SocketAddr) {
        self.peers.write().insert(fingerprint.into(), addr);
    }
}

#[async_trait]
impl Tunnel for NullTunnel {
    async fn start(&self, listen_port: u16) -> Result<SocketAddr, TunnelError> {
        Ok(SocketAddr::from(([0, 0, 0, 0], listen_port)))
    }

    async fn peer_endpoint(&self, fingerprint: &str) -> Result<SocketAddr, TunnelError> {
        self.peers
            .read()
            .get(fingerprint)
            .copied()
            .ok_or_else(|| TunnelError::PeerNotFound(fingerprint.to_string()))
    }

    async fn stop(&self) -> Result<(), TunnelError> {
        Ok(())
    }
}

/// 按类型创建隧道。
pub fn create_tunnel(kind: TunnelKind) -> Result<Box<dyn Tunnel>, TunnelError> {
    match kind {
        TunnelKind::Direct => Ok(Box::new(NullTunnel::new())),
        TunnelKind::Tailnet => {
            #[cfg(feature = "tailscale")]
            {
                Ok(Box::new(tailscale::TailscaleTunnel::new()))
            }
            #[cfg(not(feature = "tailscale"))]
            {
                Err(TunnelError::Unsupported(
                    "当前构建未启用 tailscale feature".to_string(),
                ))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn tokio_packet_io_roundtrip_on_loopback() {
        let receiver = TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap();
        let sender = TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap();
        let receiver_addr = receiver.local_addr().unwrap();

        let sent = sender.send_to(b"ping", receiver_addr).await.unwrap();
        assert_eq!(sent, 4);

        let mut buffer = [0u8; 16];
        let (len, from) = receiver.recv_from(&mut buffer).await.unwrap();
        assert_eq!(&buffer[..len], b"ping");
        assert_eq!(from, sender.local_addr().unwrap());
    }

    #[test]
    fn null_tunnel_registers_peer() {
        let tunnel = NullTunnel::new();
        let addr: SocketAddr = "100.64.0.7:47833".parse().unwrap();
        tunnel.register_peer("fingerprint-a", addr);
        assert_eq!(
            futures_lite_block_on(tunnel.peer_endpoint("fingerprint-a")).unwrap(),
            addr
        );
        assert!(futures_lite_block_on(tunnel.peer_endpoint("missing")).is_err());
    }

    /// 测试里没有 async runtime 时，用最小 executor 驱动一次 future。
    fn futures_lite_block_on<F: std::future::Future>(future: F) -> F::Output {
        tokio::runtime::Builder::new_current_thread()
            .build()
            .unwrap()
            .block_on(future)
    }
}
