// SPDX-License-Identifier: AGPL-3.0-or-later

//! 隧道抽象：直连（Ornova 打洞/局域网）与 Tailnet 承载两种路径共用同一 trait。
//!
//! - Windows：feature `tailscale` 打开时可用官方 tailscale crate（0.7.1，进程内 tsnet 级嵌入）；
//! - Android：官方不支持，走 Ornova 直连，不启用该 feature。

use std::collections::HashMap;
use std::net::SocketAddr;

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
    #[error("当前构建不支持该隧道类型: {0}")]
    Unsupported(String),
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
