// SPDX-License-Identifier: AGPL-3.0-or-later

//! 引擎对象：KMP 侧唯一句柄。
//!
//! M1.5：真实身份、UDP 会话、局域网发现、信令寻址与 Tailscale 双路径已接通；
//! 流媒体管线（Sunshine/Moonlight）在 M2 接入。

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use base64::Engine as _;
use mofo_mini_backend::MiniBackend;
use mofo_session::{
    fingerprint_hex, ClientSession, HostHandle, HostSession, SessionError, SignalingClient,
    HANDSHAKE_TIMEOUT, SESSION_PORT,
};
#[cfg(feature = "tailscale")]
use mofo_tunnel::Tunnel;
use mofo_tunnel::{PacketIo, TokioPacketIo};
use ornova::crypto::{IdentityKey, KeyFile};
use parking_lot::Mutex;
use tokio::runtime::Runtime;

#[cfg(feature = "tailscale")]
use mofo_tunnel::tailscale::TailscaleTunnel;

use crate::error::EngineError;
use crate::types::{DeviceInfo, EngineConfig, EngineStatus};

struct EngineInner {
    config: Option<EngineConfig>,
    identity: Option<Arc<IdentityKey>>,
    fingerprint: Option<String>,
    backend: Option<Arc<MiniBackend>>,
    signal: Option<Arc<SignalingClient>>,
    host: Option<HostHandle>,
    #[cfg(feature = "tailscale")]
    tailscale: Option<Arc<TailscaleTunnel>>,
    sessions: HashMap<String, ClientSession>,
    next_session: u64,
    status: EngineStatus,
}

/// 引擎主对象，Kotlin 侧通过 UniFFI 生成绑定持有。
#[derive(uniffi::Object)]
pub struct MofoEngine {
    inner: Mutex<EngineInner>,
    /// 引擎自持的异步运行时；UniFFI 从 Kotlin 同步调用时没有外部 runtime。
    runtime: OnceLock<Runtime>,
}

#[uniffi::export]
impl MofoEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(EngineInner {
                config: None,
                identity: None,
                fingerprint: None,
                backend: None,
                signal: None,
                host: None,
                #[cfg(feature = "tailscale")]
                tailscale: None,
                sessions: HashMap::new(),
                next_session: 0,
                status: EngineStatus::Idle,
            }),
            runtime: OnceLock::new(),
        })
    }

    /// 初始化引擎：加载/生成身份密钥，建立设备表与信令客户端。
    pub fn init(&self, config: EngineConfig) -> Result<(), EngineError> {
        let mut inner = self.inner.lock();
        if inner.config.is_some() {
            return Err(EngineError::AlreadyInitialized);
        }

        let identity = match config.key_path.as_deref() {
            Some(path) => {
                let text = std::fs::read_to_string(path)
                    .map_err(|error| EngineError::Io(format!("读取密钥文件失败: {error}")))?;
                let key_file = KeyFile::from_json(&text)
                    .map_err(|error| EngineError::Protocol(format!("解析密钥文件失败: {error}")))?;
                Arc::new(
                    key_file
                        .import_identity()
                        .map_err(|error| EngineError::Protocol(error.to_string()))?,
                )
            }
            None => Arc::new(IdentityKey::generate()),
        };
        let fingerprint = fingerprint_hex(&identity.fingerprint());
        let backend = MiniBackend::new(
            config.device_name.clone(),
            fingerprint.clone(),
            SESSION_PORT,
        );
        let signal = match config.backend_url.as_deref() {
            Some(url) => Some(Arc::new(
                SignalingClient::new_with_pin(url, config.server_cert_fingerprint.clone())
                    .map_err(|error| EngineError::Session(error.to_string()))?,
            )),
            None => None,
        };

        inner.identity = Some(identity);
        inner.fingerprint = Some(fingerprint);
        inner.backend = Some(backend);
        inner.signal = signal;
        inner.config = Some(config);
        inner.status = EngineStatus::Idle;
        Ok(())
    }

    /// 启动局域网发现（UDP 47832 广播）。
    pub fn start_discovery(&self) -> Result<(), EngineError> {
        let backend = self
            .inner
            .lock()
            .backend
            .clone()
            .ok_or(EngineError::NotInitialized)?;
        self.runtime()?.spawn(async move {
            if let Err(error) = backend.start_beacon().await {
                eprintln!("beacon 启动失败: {error}");
            }
        });
        self.inner.lock().status = EngineStatus::Discovering;
        Ok(())
    }

    /// 作为被控端启动监听（直连/局域网路径）。
    pub fn start_host(&self) -> Result<(), EngineError> {
        let identity = self.identity()?;
        let backend = self
            .inner
            .lock()
            .backend
            .clone()
            .ok_or(EngineError::NotInitialized)?;
        let runtime = self.runtime()?;
        let io = runtime
            .block_on(TokioPacketIo::bind(SocketAddr::from((
                [0, 0, 0, 0],
                SESSION_PORT,
            ))))
            .map_err(|error| EngineError::TunnelFailed(error.to_string()))?;
        self.publish_presence(SESSION_PORT)?;
        let host = HostSession::start(Arc::new(io), identity)
            .map_err(|error| EngineError::Session(error.to_string()))?;
        {
            let mut inner = self.inner.lock();
            inner.host = Some(host);
            inner.status = EngineStatus::Hosting;
        }
        runtime.spawn(async move {
            let _ = backend.start_beacon().await;
        });
        Ok(())
    }

    /// 作为被控端在 Tailnet 上监听（需先 start_tailscale）。
    pub fn start_host_tailnet(&self) -> Result<String, EngineError> {
        #[cfg(feature = "tailscale")]
        {
            let identity = self.identity()?;
            let tunnel =
                self.inner.lock().tailscale.clone().ok_or_else(|| {
                    EngineError::TunnelFailed("请先调用 start_tailscale".to_string())
                })?;
            let runtime = self.runtime()?;
            let io = runtime
                .block_on(tunnel.open_packet_io())
                .map_err(|error| EngineError::TunnelFailed(error.to_string()))?;
            let local = io
                .local_addr()
                .map_err(|error| EngineError::TunnelFailed(error.to_string()))?;
            let host = HostSession::start(io, identity)
                .map_err(|error| EngineError::Session(error.to_string()))?;
            let mut inner = self.inner.lock();
            if let Some(old_host) = inner.host.take() {
                old_host.stop();
            }
            inner.host = Some(host);
            inner.status = EngineStatus::Hosting;
            Ok(local.to_string())
        }
        #[cfg(not(feature = "tailscale"))]
        {
            Err(EngineError::NotImplemented(
                "当前 dll 未启用 tailscale feature".to_string(),
            ))
        }
    }

    /// 启动进程内 Tailscale 节点，返回 tailnet 地址。
    pub fn start_tailscale(&self) -> Result<String, EngineError> {
        #[cfg(feature = "tailscale")]
        {
            let (auth_key, fingerprint) = {
                let inner = self.inner.lock();
                let config = inner.config.as_ref().ok_or(EngineError::NotInitialized)?;
                let auth_key = config.tailscale_auth_key.clone().ok_or_else(|| {
                    EngineError::TunnelFailed("未配置 Tailscale auth key".to_string())
                })?;
                let fingerprint = inner
                    .fingerprint
                    .clone()
                    .ok_or(EngineError::NotInitialized)?;
                (auth_key, fingerprint)
            };

            let state_dir = std::env::temp_dir().join("mofo-remote-ts");
            std::fs::create_dir_all(&state_dir)
                .map_err(|error| EngineError::Io(format!("创建状态目录失败: {error}")))?;
            let short = fingerprint.get(..8).unwrap_or("node");
            let tunnel = Arc::new(
                TailscaleTunnel::new()
                    .with_auth_key(auth_key)
                    .with_state_path(state_dir.join("tsrs_keys.json"))
                    .with_hostname(format!("mofo-{short}")),
            );
            let addr = self
                .runtime()?
                .block_on(tunnel.start(SESSION_PORT))
                .map_err(|error| EngineError::TunnelFailed(error.to_string()))?;
            self.inner.lock().tailscale = Some(tunnel);
            Ok(addr.to_string())
        }
        #[cfg(not(feature = "tailscale"))]
        {
            Err(EngineError::NotImplemented(
                "当前 dll 未启用 tailscale feature".to_string(),
            ))
        }
    }

    /// 连接指定设备（先查局域网设备表，再走信令寻址），返回会话 ID。
    pub fn connect(&self, fingerprint: String) -> Result<String, EngineError> {
        self.inner.lock().status = EngineStatus::Connecting {
            peer: fingerprint.clone(),
        };
        match self.connect_inner(fingerprint) {
            Ok(session_id) => Ok(session_id),
            Err(error) => {
                self.inner.lock().status = EngineStatus::Error {
                    message: error.to_string(),
                };
                Err(error)
            }
        }
    }

    /// 通过 Tailnet 连接对端（addr 为 tailnet IP:port）。
    pub fn connect_tailnet(
        &self,
        fingerprint: String,
        addr: String,
    ) -> Result<String, EngineError> {
        #[cfg(feature = "tailscale")]
        {
            let identity = self.identity()?;
            let tunnel =
                self.inner.lock().tailscale.clone().ok_or_else(|| {
                    EngineError::TunnelFailed("请先调用 start_tailscale".to_string())
                })?;
            let peer: SocketAddr = addr
                .parse()
                .map_err(|_| EngineError::Io(format!("无效的 tailnet 地址: {addr}")))?;
            let runtime = self.runtime()?;
            let io: Arc<dyn PacketIo> = runtime
                .block_on(tunnel.open_packet_io())
                .map_err(|error| EngineError::TunnelFailed(error.to_string()))?;
            let client = runtime
                .block_on(ClientSession::connect(
                    io,
                    peer,
                    identity,
                    Some(&fingerprint),
                    HANDSHAKE_TIMEOUT,
                ))
                .map_err(|error| EngineError::Session(error.to_string()))?;
            let mut inner = self.inner.lock();
            inner.next_session += 1;
            let session_id = format!("t{}", inner.next_session);
            inner.sessions.insert(session_id.clone(), client);
            inner.status = EngineStatus::Connected { peer: fingerprint };
            Ok(session_id)
        }
        #[cfg(not(feature = "tailscale"))]
        {
            let _ = (fingerprint, addr);
            Err(EngineError::NotImplemented(
                "当前 dll 未启用 tailscale feature".to_string(),
            ))
        }
    }

    /// 发送加密数据。
    pub fn send(&self, session_id: String, data: Vec<u8>) -> Result<(), EngineError> {
        let mut session = self.take_session(&session_id)?;
        let result = self
            .runtime()?
            .block_on(session.send(&data))
            .map_err(|error| EngineError::Session(error.to_string()));
        self.inner.lock().sessions.insert(session_id, session);
        result
    }

    /// 接收加密数据；超时返回 None。
    pub fn recv(
        &self,
        session_id: String,
        timeout_ms: u64,
    ) -> Result<Option<Vec<u8>>, EngineError> {
        let mut session = self.take_session(&session_id)?;
        let result = self
            .runtime()?
            .block_on(session.recv(Duration::from_millis(timeout_ms)));
        self.inner.lock().sessions.insert(session_id, session);
        match result {
            Ok(data) => Ok(Some(data)),
            Err(SessionError::HandshakeTimeout) => Ok(None),
            Err(error) => Err(EngineError::Session(error.to_string())),
        }
    }

    /// 断开会话。
    pub fn disconnect(&self, session_id: String) -> Result<(), EngineError> {
        let mut session = self.take_session(&session_id)?;
        let _ = self.runtime()?.block_on(session.close());
        self.inner.lock().status = EngineStatus::Idle;
        Ok(())
    }

    /// 当前发现的局域网设备。
    pub fn get_devices(&self) -> Result<Vec<DeviceInfo>, EngineError> {
        let backend = self
            .inner
            .lock()
            .backend
            .clone()
            .ok_or(EngineError::NotInitialized)?;
        Ok(backend
            .devices()
            .into_iter()
            .map(|device| DeviceInfo {
                fingerprint: device.fingerprint,
                name: device.name,
                source: "lan-beacon".to_string(),
            })
            .collect())
    }

    /// 当前状态快照。
    pub fn status(&self) -> EngineStatus {
        self.inner.lock().status.clone()
    }
}

impl MofoEngine {
    fn connect_inner(&self, fingerprint: String) -> Result<String, EngineError> {
        let identity = self.identity()?;
        let (backend, signal, local_fp, device_name) = {
            let inner = self.inner.lock();
            (
                inner.backend.clone().ok_or(EngineError::NotInitialized)?,
                inner.signal.clone(),
                inner
                    .fingerprint
                    .clone()
                    .ok_or(EngineError::NotInitialized)?,
                inner
                    .config
                    .as_ref()
                    .map(|config| config.device_name.clone())
                    .ok_or(EngineError::NotInitialized)?,
            )
        };
        let runtime = self.runtime()?;

        let lan_addr = backend
            .devices()
            .into_iter()
            .find(|device| device.fingerprint == fingerprint)
            .map(|device| SocketAddr::new(device.addr.ip(), device.session_port));

        // 先绑定本地 UDP 端口，注册时才能上报真实端口。
        let io = runtime
            .block_on(TokioPacketIo::bind(SocketAddr::from(([0, 0, 0, 0], 0))))
            .map_err(|error| EngineError::TunnelFailed(error.to_string()))?;
        let local_port = io
            .local_addr()
            .map_err(|error| EngineError::TunnelFailed(error.to_string()))?
            .port();

        let addr = match lan_addr {
            Some(addr) => addr,
            None => {
                let signal =
                    signal.ok_or_else(|| EngineError::SessionNotFound(fingerprint.clone()))?;
                runtime.block_on(async {
                    Self::publish_presence_with(
                        &signal,
                        &identity,
                        &local_fp,
                        &device_name,
                        local_port,
                    )
                    .await?;
                    let response = signal
                        .lookup(&fingerprint)
                        .await
                        .map_err(|error| EngineError::Session(error.to_string()))?;
                    if !response.target.online {
                        return Err(EngineError::SessionNotFound(fingerprint.clone()));
                    }
                    response
                        .target
                        .candidates
                        .iter()
                        .find_map(|candidate| {
                            format!("{}:{}", candidate.ip, candidate.port)
                                .parse::<SocketAddr>()
                                .ok()
                        })
                        .ok_or(EngineError::SessionNotFound(fingerprint.clone()))
                })?
            }
        };

        let client = runtime
            .block_on(ClientSession::connect(
                Arc::new(io),
                addr,
                identity,
                Some(&fingerprint),
                HANDSHAKE_TIMEOUT,
            ))
            .map_err(|error| EngineError::Session(error.to_string()))?;

        let mut inner = self.inner.lock();
        inner.next_session += 1;
        let session_id = format!("s{}", inner.next_session);
        inner.sessions.insert(session_id.clone(), client);
        inner.status = EngineStatus::Connected { peer: fingerprint };
        Ok(session_id)
    }

    /// 向信令后端注册并上报本端候选（未配置后端时为 no-op）。
    fn publish_presence(&self, udp_port: u16) -> Result<(), EngineError> {
        let (signal, identity, fingerprint, name) = {
            let inner = self.inner.lock();
            (
                inner.signal.clone(),
                inner.identity.clone(),
                inner.fingerprint.clone(),
                inner
                    .config
                    .as_ref()
                    .map(|config| config.device_name.clone()),
            )
        };
        let Some(signal) = signal else {
            return Ok(());
        };
        let identity = identity.ok_or(EngineError::NotInitialized)?;
        let fingerprint = fingerprint.ok_or(EngineError::NotInitialized)?;
        let name = name.ok_or(EngineError::NotInitialized)?;
        self.runtime()?.block_on(Self::publish_presence_with(
            &signal,
            &identity,
            &fingerprint,
            &name,
            udp_port,
        ))
    }

    async fn publish_presence_with(
        signal: &SignalingClient,
        identity: &IdentityKey,
        fingerprint: &str,
        name: &str,
        udp_port: u16,
    ) -> Result<(), EngineError> {
        let public_key = base64::engine::general_purpose::STANDARD.encode(identity.public());
        signal
            .register_and_publish(fingerprint, &public_key, Some(name), udp_port)
            .await
            .map_err(|error| EngineError::Session(error.to_string()))?;
        Ok(())
    }

    fn identity(&self) -> Result<Arc<IdentityKey>, EngineError> {
        self.inner
            .lock()
            .identity
            .clone()
            .ok_or(EngineError::NotInitialized)
    }

    fn take_session(&self, session_id: &str) -> Result<ClientSession, EngineError> {
        self.inner
            .lock()
            .sessions
            .remove(session_id)
            .ok_or_else(|| EngineError::SessionNotFound(session_id.to_string()))
    }

    /// 获取（必要时创建）引擎自持的 tokio 运行时。
    fn runtime(&self) -> Result<&Runtime, EngineError> {
        if let Some(runtime) = self.runtime.get() {
            return Ok(runtime);
        }
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .thread_name("mofo-engine")
            .enable_all()
            .build()
            .map_err(|error| EngineError::Io(format!("创建 tokio 运行时失败: {error}")))?;
        let _ = self.runtime.set(runtime);
        self.runtime
            .get()
            .ok_or_else(|| EngineError::Io("tokio 运行时初始化失败".to_string()))
    }
}

impl Drop for MofoEngine {
    fn drop(&mut self) {
        let inner = self.inner.get_mut();
        if let Some(host) = inner.host.take() {
            host.stop();
        }
        if let Some(backend) = inner.backend.take() {
            backend.stop_beacon();
        }
        #[cfg(feature = "tailscale")]
        if let Some(tunnel) = inner.tailscale.take() {
            if let Some(runtime) = self.runtime.get() {
                let _ = runtime.block_on(tunnel.stop());
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_config() -> EngineConfig {
        EngineConfig {
            device_name: "测试设备".to_string(),
            backend_url: None,
            tailscale_auth_key: None,
            key_path: None,
            server_cert_fingerprint: None,
        }
    }

    /// 没有外部 tokio runtime 的普通线程（等价 UniFFI 调用路径）也能启动发现。
    #[test]
    fn start_discovery_does_not_require_external_runtime() {
        let engine = MofoEngine::new();
        engine.init(test_config()).unwrap();
        let result = std::thread::spawn(move || engine.start_discovery())
            .join()
            .unwrap();
        assert!(result.is_ok());
    }

    #[test]
    fn init_generates_real_fingerprint() {
        let engine = MofoEngine::new();
        engine.init(test_config()).unwrap();
        let fingerprint = engine.inner.lock().fingerprint.clone().unwrap();
        assert_eq!(fingerprint.len(), 32);
    }
}
