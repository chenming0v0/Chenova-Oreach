// SPDX-License-Identifier: AGPL-3.0-or-later

//! Tailnet 隧道（仅 Windows，feature = "tailscale"）。
//!
//! M1 只锁定依赖版本并把 trait 接好；真实 Device 启动与 tailnet UDP bind
//! 属于 M1.5 联调项（需要 auth key 与真实 tailnet 环境）。

use std::net::SocketAddr;

use async_trait::async_trait;

use crate::{Tunnel, TunnelError};

/// 基于官方 tailscale crate 的进程内隧道。
pub struct TailscaleTunnel {
    /// auth key 或本地 state 路径，M1.5 由 EngineConfig 注入
    pub auth_key: Option<String>,
    /// tailnet 内本机 IP，M1.5 在 Device 启动后填充
    pub tailnet_ip: Option<SocketAddr>,
}

impl TailscaleTunnel {
    pub fn new() -> Self {
        Self {
            auth_key: None,
            tailnet_ip: None,
        }
    }
}

impl Default for TailscaleTunnel {
    fn default() -> Self {
        Self::new()
    }
}

#[async_trait]
impl Tunnel for TailscaleTunnel {
    async fn start(&self, _listen_port: u16) -> Result<SocketAddr, TunnelError> {
        Err(TunnelError::Unsupported(
            "Tailnet 隧道在 M1.5 接入".to_string(),
        ))
    }

    async fn peer_endpoint(&self, fingerprint: &str) -> Result<SocketAddr, TunnelError> {
        Err(TunnelError::PeerNotFound(fingerprint.to_string()))
    }

    async fn stop(&self) -> Result<(), TunnelError> {
        Ok(())
    }
}
