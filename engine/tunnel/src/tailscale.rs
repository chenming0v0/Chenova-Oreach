// SPDX-License-Identifier: AGPL-3.0-or-later

//! Tailnet 隧道（仅 Windows，feature = "tailscale"）。
//!
//! 进程内 tsnet 级节点：Device 直接接入 tailnet，UDP socket 走用户态 netstack，
//! 不依赖系统 Tailscale 客户端、不占用系统 VPN 槽位。

use std::collections::HashMap;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use async_trait::async_trait;
use parking_lot::RwLock;
use tailscale::Device;
use tokio::sync::Mutex;

use crate::{PacketIo, Tunnel, TunnelError};

/// 已启动的 tailnet 节点：Device 生命周期与 UDP socket。
struct ActiveTailnet {
    device: Device,
    socket: Arc<tailscale::netstack::UdpSocket>,
}

/// 基于官方 tailscale crate 的进程内隧道。
pub struct TailscaleTunnel {
    auth_key: Option<String>,
    state_path: PathBuf,
    hostname: String,
    active: Mutex<Option<ActiveTailnet>>,
    peers: RwLock<HashMap<String, SocketAddr>>,
}

impl TailscaleTunnel {
    /// 未配置构造：`start` 会返回明确错误，避免静默失败。
    pub fn new() -> Self {
        Self {
            auth_key: None,
            state_path: PathBuf::from("tsrs_keys.json"),
            hostname: "mofo-remote".to_string(),
            active: Mutex::new(None),
            peers: RwLock::new(HashMap::new()),
        }
    }

    /// 从环境变量读取配置（TS_AUTH_KEY / TS_HOSTNAME）。
    pub fn from_env() -> Self {
        let mut tunnel = Self::new();
        tunnel.auth_key = tailscale::config::auth_key_from_env();
        if let Ok(hostname) = std::env::var("TS_HOSTNAME") {
            tunnel.hostname = hostname;
        }
        tunnel
    }

    /// 设置 auth key（`tskey-auth-...`）。
    pub fn with_auth_key(mut self, auth_key: impl Into<String>) -> Self {
        self.auth_key = Some(auth_key.into());
        self
    }

    /// 设置节点状态文件路径（首次启动自动生成密钥）。
    pub fn with_state_path(mut self, state_path: impl Into<PathBuf>) -> Self {
        self.state_path = state_path.into();
        self
    }

    /// 设置 tailnet 内节点名。
    pub fn with_hostname(mut self, hostname: impl Into<String>) -> Self {
        self.hostname = hostname.into();
        self
    }

    /// 登记对端：fingerprint → tailnet 地址（由信令/发现层写入）。
    pub fn register_peer(&self, fingerprint: impl Into<String>, addr: SocketAddr) {
        self.peers.write().insert(fingerprint.into(), addr);
    }

    /// 打开数据面通道（须先 `start`）。
    pub async fn open_packet_io(&self) -> Result<Arc<dyn PacketIo>, TunnelError> {
        let active = self.active.lock().await;
        let active = active
            .as_ref()
            .ok_or_else(|| TunnelError::StartFailed("tailnet 尚未启动".to_string()))?;
        Ok(Arc::new(TailnetPacketIo {
            socket: active.socket.clone(),
        }))
    }

    /// 等待节点上线并取得 tailnet IPv4（最多 60 秒）。
    async fn wait_online(device: &Device) -> Result<std::net::Ipv4Addr, TunnelError> {
        for _ in 0..120 {
            match device.ipv4_addr().await {
                Ok(ip) if !ip.is_unspecified() => return Ok(ip),
                _ => tokio::time::sleep(Duration::from_millis(500)).await,
            }
        }
        Err(TunnelError::StartFailed(
            "tailnet 节点 60 秒内未上线（检查 auth key 与网络）".to_string(),
        ))
    }
}

impl Default for TailscaleTunnel {
    fn default() -> Self {
        Self::new()
    }
}

#[async_trait]
impl Tunnel for TailscaleTunnel {
    async fn start(&self, listen_port: u16) -> Result<SocketAddr, TunnelError> {
        let mut active = self.active.lock().await;
        if let Some(existing) = active.as_ref() {
            return Ok(existing.socket.local_addr());
        }

        let auth_key = self
            .auth_key
            .clone()
            .ok_or_else(|| TunnelError::StartFailed("未配置 Tailscale auth key".to_string()))?;

        let mut config = tailscale::Config::default_with_key_file(&self.state_path)
            .await
            .map_err(|error| {
                TunnelError::StartFailed(format!(
                    "加载 tailscale 状态文件 {} 失败: {error}",
                    self.state_path.display()
                ))
            })?;
        config.client_name = Some("MoFo Remote".to_string());
        config.requested_hostname = Some(self.hostname.clone());

        let device = Device::new(&config, Some(auth_key))
            .await
            .map_err(|error| {
                TunnelError::StartFailed(format!("tailscale 设备启动失败: {error}"))
            })?;

        let ip = Self::wait_online(&device).await?;
        let socket = device
            .udp_bind(SocketAddr::from((ip, listen_port)))
            .await
            .map_err(|error| TunnelError::StartFailed(format!("tailnet UDP 绑定失败: {error}")))?;
        let local = socket.local_addr();

        *active = Some(ActiveTailnet {
            device,
            socket: Arc::new(socket),
        });
        Ok(local)
    }

    async fn peer_endpoint(&self, fingerprint: &str) -> Result<SocketAddr, TunnelError> {
        self.peers
            .read()
            .get(fingerprint)
            .copied()
            .ok_or_else(|| TunnelError::PeerNotFound(fingerprint.to_string()))
    }

    async fn stop(&self) -> Result<(), TunnelError> {
        let mut active = self.active.lock().await;
        if let Some(state) = active.take() {
            state.device.shutdown(Some(Duration::from_secs(5))).await;
        }
        Ok(())
    }
}

/// Tailnet 数据面通道（用户态 netstack）。
pub struct TailnetPacketIo {
    socket: Arc<tailscale::netstack::UdpSocket>,
}

#[async_trait]
impl PacketIo for TailnetPacketIo {
    fn local_addr(&self) -> Result<SocketAddr, TunnelError> {
        Ok(self.socket.local_addr())
    }

    async fn send_to(&self, buf: &[u8], addr: SocketAddr) -> Result<usize, TunnelError> {
        self.socket
            .send_to(addr, buf)
            .await
            .map_err(|error| TunnelError::Io(format!("tailnet 发送到 {addr} 失败: {error}")))?;
        Ok(buf.len())
    }

    async fn recv_from(&self, buf: &mut [u8]) -> Result<(usize, SocketAddr), TunnelError> {
        let (addr, len) = self
            .socket
            .recv_from(buf)
            .await
            .map_err(|error| TunnelError::Io(format!("tailnet 接收失败: {error}")))?;
        Ok((len, addr))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn start_without_auth_key_fails_clearly() {
        let tunnel = TailscaleTunnel::new().with_state_path("test-keys.json");
        let error = tunnel.start(47833).await.unwrap_err();
        assert!(error.to_string().contains("auth key"));
    }

    #[tokio::test]
    async fn peer_registry_roundtrip() {
        let tunnel = TailscaleTunnel::new();
        let addr: SocketAddr = "100.64.0.9:47833".parse().unwrap();
        tunnel.register_peer("fp-b", addr);
        assert_eq!(tunnel.peer_endpoint("fp-b").await.unwrap(), addr);
        assert!(tunnel.peer_endpoint("missing").await.is_err());
    }
}
