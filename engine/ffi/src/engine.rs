// SPDX-License-Identifier: AGPL-3.0-or-later

//! 引擎对象：KMP 侧唯一句柄。
//!
//! M1.5：真实身份、UDP 会话、局域网发现、信令寻址与 Tailscale 双路径已接通；
//! 流媒体管线（Sunshine/Moonlight）在 M2 接入。

use std::collections::HashMap;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use base64::Engine as _;
use mofo_audio::{AudioPlayer, OpusStreamConfig};
use mofo_mini_backend::MiniBackend;
use mofo_moonlight::{
    self, MoonlightSession, ServerInfo as MoonlightServerInfo, SessionEvent, StreamConfig,
};
use mofo_pairing::{
    ClientIdentity, HttpApi, LaunchOptions, PairOptions, PairedHost, RemoteInputKey,
};
use mofo_session::{
    fingerprint_hex, ClientSession, HostHandle, HostSession, SessionError, SignalingClient,
    HANDSHAKE_TIMEOUT, SESSION_PORT,
};
use mofo_sunshine_host::SunshineHost;
#[cfg(feature = "tailscale")]
use mofo_tunnel::Tunnel;
use mofo_tunnel::{PacketIo, TokioPacketIo};
use mofo_video::H264Decoder;
use ornova::crypto::{IdentityKey, KeyFile};
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use tokio::runtime::Runtime;

#[cfg(feature = "tailscale")]
use mofo_tunnel::tailscale::TailscaleTunnel;

use crate::error::EngineError;
use crate::types::{
    AccountInfo, AccountSession, AppInfo, DeviceInfo, EngineConfig, EngineStatus, FrameSink,
    PairedHostInfo, PendingPairingInfo, TailscaleStatus,
};

/// 已持久化的配对信息。
#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedPairing {
    https_port: u16,
    server_cert_pem: String,
    app_version: String,
    server_version: String,
}

/// 已持久化的账号登录会话（M2 简化：token 明文存于用户目录）。
#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedAccount {
    id: String,
    name: String,
    kind: String,
    backend_url: String,
    token: String,
}

/// 已持久化的设备名。
#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedDevice {
    name: String,
}

/// 活动串流句柄。
struct StreamHandle {
    id: String,
    host: String,
    session: Option<MoonlightSession>,
    stop: Arc<AtomicBool>,
    decoder_thread: Option<JoinHandle<()>>,
    event_thread: Option<JoinHandle<()>>,
    audio_thread: Option<JoinHandle<()>>,
}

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
    pairing_identity: Option<Arc<ClientIdentity>>,
    paired_hosts: HashMap<String, PairedHost>,
    stream: Option<StreamHandle>,
    sunshine: Option<Arc<SunshineHost>>,
    account: Option<AccountSession>,
    device_name: String,
    tailscale_addr: Option<String>,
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
                pairing_identity: None,
                paired_hosts: HashMap::new(),
                stream: None,
                sunshine: None,
                account: None,
                device_name: String::new(),
                tailscale_addr: None,
                status: EngineStatus::Idle,
            }),
            runtime: OnceLock::new(),
        })
    }

    /// 初始化引擎：加载/生成身份密钥，建立设备表与信令客户端。
    pub fn init(&self, mut config: EngineConfig) -> Result<(), EngineError> {
        let mut inner = self.inner.lock();
        if inner.config.is_some() {
            return Err(EngineError::AlreadyInitialized);
        }

        if let Some(name) = load_device_name() {
            if !name.trim().is_empty() {
                config.device_name = name;
            }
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
        inner.device_name = inner
            .config
            .as_ref()
            .map(|config| config.device_name.clone())
            .unwrap_or_default();
        inner.account = load_account();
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
            {
                let mut inner = self.inner.lock();
                inner.tailscale = Some(tunnel);
                inner.tailscale_addr = Some(addr.to_string());
            }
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

    /// 配对一个 Sunshine / GameStream 主机。
    pub fn pair(&self, host: String, pin: String) -> Result<PairedHostInfo, EngineError> {
        let identity = self.pairing_identity()?;
        let options = PairOptions::new(host.clone(), pin);
        let paired = mofo_pairing::pair(&identity, &options)
            .map_err(|error| EngineError::Pairing(error.to_string()))?;
        let info = PairedHostInfo {
            server_cert_pem: paired.server_cert_pem.clone(),
            server_version: paired.server_version.clone(),
            https_port: paired.https_port,
        };
        let mut inner = self.inner.lock();
        inner.paired_hosts.insert(host, paired);
        self.save_paired(&inner)?;
        Ok(info)
    }

    /// 获取已配对主机的应用列表。
    pub fn list_apps(&self, host: String) -> Result<Vec<AppInfo>, EngineError> {
        let (identity, paired) = self.pairing_context(&host)?;
        let api = HttpApi::new(&paired, &identity)
            .map_err(|error| EngineError::Pairing(error.to_string()))?;
        let apps = api
            .app_list()
            .map_err(|error| EngineError::Pairing(error.to_string()))?;
        Ok(apps
            .into_iter()
            .map(|app| AppInfo {
                id: app.id.to_string(),
                title: app.title,
            })
            .collect())
    }

    /// 启动 Moonlight 串流，返回串流会话 ID。
    #[allow(clippy::too_many_arguments)]
    pub fn start_stream(
        &self,
        host: String,
        app_id: String,
        width: u32,
        height: u32,
        fps: u32,
        bitrate_kbps: u32,
        sink: Arc<dyn FrameSink>,
    ) -> Result<String, EngineError> {
        self.start_stream_with_audio(host, app_id, width, height, fps, bitrate_kbps, true, sink)
    }

    /// 启动 Moonlight 串流，可显式关闭音频。
    #[allow(clippy::too_many_arguments)]
    pub fn start_stream_with_audio(
        &self,
        host: String,
        app_id: String,
        width: u32,
        height: u32,
        fps: u32,
        bitrate_kbps: u32,
        audio: bool,
        sink: Arc<dyn FrameSink>,
    ) -> Result<String, EngineError> {
        if self.inner.lock().stream.is_some() {
            return Err(EngineError::Streaming("已有串流在进行".to_string()));
        }

        let (identity, paired) = self.pairing_context(&host)?;
        let api = HttpApi::new(&paired, &identity)
            .map_err(|error| EngineError::Pairing(error.to_string()))?;
        let info = api
            .server_info()
            .map_err(|error| EngineError::Pairing(error.to_string()))?;

        let resolved_app_id = if app_id.trim().is_empty() {
            api.app_list()
                .map_err(|error| EngineError::Pairing(error.to_string()))?
                .first()
                .map(|app| app.id)
                .ok_or_else(|| EngineError::Streaming("主机没有可启动的应用".to_string()))?
        } else {
            app_id
                .trim()
                .parse::<u32>()
                .map_err(|_| EngineError::Streaming(format!("非法应用 ID: {app_id}")))?
        };

        let input_key = RemoteInputKey::random();
        let input_key_bytes = input_key.key;
        let input_iv_bytes = input_key.iv;
        let launch_options = LaunchOptions {
            app_id: resolved_app_id,
            width,
            height,
            fps,
            bitrate_kbps,
            hdr: false,
            sops: true,
            input_key,
        };
        let launched = api
            .launch(&launch_options)
            .map_err(|error| EngineError::Pairing(error.to_string()))?;

        let server = MoonlightServerInfo {
            address: host.clone(),
            app_version: info.app_version,
            gfe_version: info.gfe_version,
            rtsp_session_url: Some(launched.rtsp_url),
            codec_mode_support: info.server_codec_mode_support as i32,
        };
        let config = StreamConfig {
            width: width as i32,
            height: height as i32,
            fps: fps as i32,
            bitrate_kbps: bitrate_kbps as i32,
            remote_input_aes_key: input_key_bytes,
            remote_input_aes_iv: input_iv_bytes,
            ..StreamConfig::default()
        };

        let (video_tx, video_rx) = crossbeam_channel::unbounded::<Vec<u8>>();
        let (event_tx, event_rx) = crossbeam_channel::unbounded::<SessionEvent>();
        let (audio_tx, audio_rx) = crossbeam_channel::bounded(64);
        let audio_sender = if audio { Some(audio_tx) } else { None };
        let session =
            MoonlightSession::start_with_audio(server, config, video_tx, event_tx, audio_sender)
                .map_err(|error| {
                    let _ = api.quit();
                    EngineError::Streaming(error.to_string())
                })?;

        let stop = Arc::new(AtomicBool::new(false));

        let decoder_stop = Arc::clone(&stop);
        let decoder_sink = Arc::clone(&sink);
        let decoder_thread = std::thread::Builder::new()
            .name("mofo-h264-decode".to_string())
            .spawn(move || {
                let mut decoder = match H264Decoder::new() {
                    Ok(decoder) => decoder,
                    Err(error) => {
                        decoder_sink.on_stream_event("decode-error".to_string(), error.to_string());
                        return;
                    }
                };
                decoder_sink.on_stream_event("decode-ready".to_string(), String::new());
                loop {
                    if decoder_stop.load(Ordering::SeqCst) {
                        break;
                    }
                    match video_rx.recv_timeout(Duration::from_millis(200)) {
                        Ok(frame) => match decoder.decode(&frame) {
                            Ok(Some(frame)) => decoder_sink.on_frame(
                                frame.width as u32,
                                frame.height as u32,
                                frame.rgba,
                            ),
                            Ok(None) => {}
                            Err(error) => decoder_sink
                                .on_stream_event("decode-error".to_string(), error.to_string()),
                        },
                        Err(crossbeam_channel::RecvTimeoutError::Timeout) => {}
                        Err(crossbeam_channel::RecvTimeoutError::Disconnected) => break,
                    }
                }
            })
            .map_err(|error| EngineError::Streaming(error.to_string()))?;

        let event_stop = Arc::clone(&stop);
        let event_sink = Arc::clone(&sink);
        let event_thread = std::thread::Builder::new()
            .name("mofo-stream-events".to_string())
            .spawn(move || {
                while let Ok(event) = event_rx.recv() {
                    let (kind, message) = describe_event(&event);
                    event_sink.on_stream_event(kind, message);
                    let terminal = match &event {
                        SessionEvent::Terminated(_) => true,
                        SessionEvent::StartReturned(code) => *code != 0,
                        _ => false,
                    };
                    if terminal {
                        event_stop.store(true, Ordering::SeqCst);
                        break;
                    }
                }
            })
            .map_err(|error| EngineError::Streaming(error.to_string()))?;

        let audio_thread = if audio {
            let audio_stop = Arc::clone(&stop);
            Some(
                std::thread::Builder::new()
                    .name("mofo-audio-decode".to_string())
                    .spawn(move || {
                        let mut player: Option<AudioPlayer> = None;
                        loop {
                            if audio_stop.load(Ordering::SeqCst) {
                                break;
                            }
                            match audio_rx.recv_timeout(Duration::from_millis(200)) {
                                Ok(packet) => {
                                    if player.is_none() {
                                        player = Some(AudioPlayer::new(OpusStreamConfig {
                                            sample_rate: packet.config.sample_rate,
                                            channels: packet.config.channels,
                                            streams: packet.config.streams,
                                            coupled_streams: packet.config.coupled_streams,
                                            samples_per_frame: packet.config.samples_per_frame,
                                            mapping: packet.config.mapping,
                                        }));
                                    }
                                    if let Some(player) = player.as_mut() {
                                        if let Err(error) = player.push_packet(&packet.data) {
                                            eprintln!("[audio] Opus 解码失败: {error}");
                                        }
                                    }
                                }
                                Err(crossbeam_channel::RecvTimeoutError::Timeout) => {}
                                Err(crossbeam_channel::RecvTimeoutError::Disconnected) => break,
                            }
                        }
                        if let Some(player) = player.as_ref() {
                            eprintln!("[audio] 会话统计: {:?}", player.stats());
                        }
                    })
                    .map_err(|error| EngineError::Streaming(error.to_string()))?,
            )
        } else {
            None
        };

        let mut inner = self.inner.lock();
        inner.next_session += 1;
        let stream_id = format!("stream{}", inner.next_session);
        inner.stream = Some(StreamHandle {
            id: stream_id.clone(),
            host: host.clone(),
            session: Some(session),
            stop,
            decoder_thread: Some(decoder_thread),
            event_thread: Some(event_thread),
            audio_thread,
        });
        inner.status = EngineStatus::Connected { peer: host };
        Ok(stream_id)
    }

    /// 停止串流。
    pub fn stop_stream(&self, session_id: String) -> Result<(), EngineError> {
        let mut handle = {
            let mut inner = self.inner.lock();
            match inner.stream.take() {
                Some(handle) if handle.id == session_id => handle,
                Some(handle) => {
                    inner.stream = Some(handle);
                    return Err(EngineError::SessionNotFound(session_id));
                }
                None => return Err(EngineError::SessionNotFound(session_id)),
            }
        };
        handle.stop.store(true, Ordering::SeqCst);
        if let Some(mut session) = handle.session.take() {
            session.stop();
        }
        if let Some(thread) = handle.decoder_thread.take() {
            let _ = thread.join();
        }
        if let Some(thread) = handle.event_thread.take() {
            let _ = thread.join();
        }
        if let Some(thread) = handle.audio_thread.take() {
            let _ = thread.join();
        }
        if let Ok((identity, paired)) = self.pairing_context(&handle.host) {
            if let Ok(api) = HttpApi::new(&paired, &identity) {
                let _ = api.quit();
            }
        }
        self.inner.lock().status = EngineStatus::Idle;
        Ok(())
    }

    /// 启动内置便携版 Sunshine 被控端。
    ///
    /// `sunshine_dir` 为含 sunshine.exe 的便携目录；`port` 为 Sunshine HTTP 端口。
    /// 返回状态说明（含 Web 管理地址与固定凭据）。
    pub fn start_sunshine(&self, sunshine_dir: String, port: u32) -> Result<String, EngineError> {
        let port = u16::try_from(port).map_err(|_| EngineError::Io(format!("非法端口: {port}")))?;
        if port < 1024 {
            return Err(EngineError::Io("端口必须 >= 1024".to_string()));
        }
        let host = SunshineHost::new(&sunshine_dir);
        host.ensure_layout()
            .map_err(|error| EngineError::Io(error.to_string()))?;
        host.set_credentials("mofo", "mofo-m2")
            .map_err(|error| EngineError::Io(error.to_string()))?;
        host.write_config(port)
            .map_err(|error| EngineError::Io(error.to_string()))?;
        host.start()
            .map_err(|error| EngineError::Io(error.to_string()))?;
        let status = host.status();
        let mut inner = self.inner.lock();
        if let Some(previous) = inner.sunshine.take() {
            let _ = previous.stop();
        }
        inner.sunshine = Some(Arc::new(host));
        Ok(format!(
            "Sunshine 已启动：web=https://127.0.0.1:47990 user=mofo pass=mofo-m2 pid={:?}",
            status.pid
        ))
    }

    /// 停止内置 Sunshine。
    pub fn stop_sunshine(&self) -> Result<(), EngineError> {
        let host = self
            .inner
            .lock()
            .sunshine
            .take()
            .ok_or_else(|| EngineError::Io("Sunshine 未启动".to_string()))?;
        host.stop()
            .map_err(|error| EngineError::Io(error.to_string()))
    }

    /// Sunshine 运行状态。
    pub fn sunshine_status(&self) -> String {
        let inner = self.inner.lock();
        match inner.sunshine.as_ref() {
            Some(host) => {
                let status = host.status();
                format!(
                    "running={} web_port_open={} pid={:?}",
                    status.running, status.web_port_open, status.pid
                )
            }
            None => "stopped".to_string(),
        }
    }

    /// 查询待批准的配对请求（宿主机侧）。
    pub fn pending_pairings(&self) -> Result<Vec<PendingPairingInfo>, EngineError> {
        let host = self
            .inner
            .lock()
            .sunshine
            .clone()
            .ok_or_else(|| EngineError::Io("Sunshine 未启动".to_string()))?;
        let runtime = self.runtime()?;
        let pairings = runtime
            .block_on(host.pending_pairings())
            .map_err(|error| EngineError::Io(error.to_string()))?;
        Ok(pairings
            .into_iter()
            .map(|pairing| PendingPairingInfo {
                id: pairing.id,
                name: pairing.name,
                address: pairing.address,
            })
            .collect())
    }

    /// 批准一个配对请求（PIN 由客户端展示，宿主输入）。
    pub fn approve_pairing(&self, pairing_id: String, pin: String) -> Result<bool, EngineError> {
        let host = self
            .inner
            .lock()
            .sunshine
            .clone()
            .ok_or_else(|| EngineError::Io("Sunshine 未启动".to_string()))?;
        let runtime = self.runtime()?;
        runtime
            .block_on(host.approve_pairing(&pairing_id, &pin, "MoFo Remote"))
            .map_err(|error| EngineError::Io(error.to_string()))
    }

    /// 相对鼠标移动。
    pub fn send_mouse_move(&self, dx: i16, dy: i16) -> Result<(), EngineError> {
        self.ensure_streaming()?;
        mofo_moonlight::send_mouse_move(dx, dy);
        Ok(())
    }

    /// 绝对鼠标位置（按参考分辨率映射）。
    pub fn send_mouse_position(
        &self,
        x: i16,
        y: i16,
        reference_width: i16,
        reference_height: i16,
    ) -> Result<(), EngineError> {
        self.ensure_streaming()?;
        mofo_moonlight::send_mouse_position(x, y, reference_width, reference_height);
        Ok(())
    }

    /// 鼠标按键（1=左 2=中 3=右）。
    pub fn send_mouse_button(&self, button: i32, pressed: bool) -> Result<(), EngineError> {
        self.ensure_streaming()?;
        mofo_moonlight::send_mouse_button(pressed, button);
        Ok(())
    }

    /// 键盘按键（Windows VK 码）。
    pub fn send_key(&self, vk: i32, pressed: bool) -> Result<(), EngineError> {
        self.ensure_streaming()?;
        mofo_moonlight::send_key(vk as i16, pressed, 0);
        Ok(())
    }

    /// 滚轮。
    pub fn send_scroll(&self, delta: i32) -> Result<(), EngineError> {
        self.ensure_streaming()?;
        mofo_moonlight::send_scroll(delta as i8);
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

    /// 登录后端账号（`kind`: official / self）。
    pub fn login_account(
        &self,
        backend_url: String,
        username: String,
        password: String,
        kind: String,
    ) -> Result<AccountSession, EngineError> {
        self.login_account_inner(backend_url, username, password, kind, false)
    }

    /// 配置/切换信令后端（URL + 可选自签证书指纹）。
    pub fn configure_backend(
        &self,
        backend_url: Option<String>,
        cert_fingerprint: Option<String>,
    ) -> Result<(), EngineError> {
        let signal = match backend_url.as_deref() {
            Some(url) => Some(Arc::new(
                SignalingClient::new_with_pin(url, cert_fingerprint.clone())
                    .map_err(|error| EngineError::Session(error.to_string()))?,
            )),
            None => None,
        };
        let mut inner = self.inner.lock();
        if let Some(config) = inner.config.as_mut() {
            config.backend_url = backend_url;
            config.server_cert_fingerprint = cert_fingerprint;
        }
        inner.signal = signal;
        Ok(())
    }

    /// 注册并登录后端账号。
    pub fn register_account(
        &self,
        backend_url: String,
        username: String,
        password: String,
        kind: String,
    ) -> Result<AccountSession, EngineError> {
        self.login_account_inner(backend_url, username, password, kind, true)
    }

    /// 退出登录并清除持久化会话。
    pub fn logout_account(&self) -> Result<bool, EngineError> {
        self.inner.lock().account = None;
        let path = data_dir().join("account.json");
        if path.exists() {
            std::fs::remove_file(path)
                .map_err(|error| EngineError::Io(format!("删除账号会话失败: {error}")))?;
        }
        Ok(true)
    }

    /// 当前登录会话。
    pub fn current_account(&self) -> Option<AccountSession> {
        self.inner.lock().account.clone()
    }

    /// 修改设备名并持久化（beacon / 注册后续立即生效）。
    pub fn set_device_name(&self, name: String) -> Result<bool, EngineError> {
        let name = name.trim().to_string();
        if name.is_empty() || name.chars().count() > 32 {
            return Err(EngineError::Io("设备名需为 1-32 个字符".to_string()));
        }
        {
            let mut inner = self.inner.lock();
            if let Some(backend) = inner.backend.as_ref() {
                backend.set_local_name(name.clone());
            }
            if let Some(config) = inner.config.as_mut() {
                config.device_name = name.clone();
            }
            inner.device_name = name.clone();
        }
        save_device_name(&name)
    }

    /// 当前设备名。
    pub fn device_name(&self) -> String {
        self.inner.lock().device_name.clone()
    }

    /// 测试后端 TCP 连接延迟（毫秒）；失败返回 0。
    pub fn measure_latency(&self, url: String) -> u32 {
        let Some((host, port)) = parse_host_port(&url) else {
            return 0;
        };
        let Ok(runtime) = self.runtime() else {
            return 0;
        };
        runtime.block_on(async move {
            let started = Instant::now();
            match tokio::time::timeout(
                Duration::from_secs(3),
                tokio::net::TcpStream::connect((host.as_str(), port)),
            )
            .await
            {
                Ok(Ok(_)) => started.elapsed().as_millis().min(u32::MAX as u128) as u32,
                _ => 0,
            }
        })
    }

    /// Tailscale 配置与运行状态。
    pub fn tailscale_status(&self) -> TailscaleStatus {
        let inner = self.inner.lock();
        let configured = inner
            .config
            .as_ref()
            .and_then(|config| config.tailscale_auth_key.as_ref())
            .is_some();
        #[cfg(feature = "tailscale")]
        let running = inner.tailscale.is_some();
        #[cfg(not(feature = "tailscale"))]
        let running = false;
        TailscaleStatus {
            configured,
            running,
            tailnet_ip: inner.tailscale_addr.clone(),
        }
    }

    /// 配置 Tailscale auth key（None 表示清除）。
    pub fn configure_tailscale(&self, auth_key: Option<String>) -> Result<(), EngineError> {
        let mut inner = self.inner.lock();
        let Some(config) = inner.config.as_mut() else {
            return Err(EngineError::NotInitialized);
        };
        config.tailscale_auth_key = auth_key;
        Ok(())
    }

    /// 当前状态快照。
    pub fn status(&self) -> EngineStatus {
        self.inner.lock().status.clone()
    }
}

impl MofoEngine {
    /// 登录/注册共用流程。
    fn login_account_inner(
        &self,
        backend_url: String,
        username: String,
        password: String,
        kind: String,
        register_first: bool,
    ) -> Result<AccountSession, EngineError> {
        if username.trim().is_empty() || password.is_empty() {
            return Err(EngineError::Io("账号和密码不能为空".to_string()));
        }
        let pin = self
            .inner
            .lock()
            .config
            .as_ref()
            .and_then(|config| config.server_cert_fingerprint.clone());
        let runtime = self.runtime()?;
        let kind = if kind.is_empty() {
            "self".to_string()
        } else {
            kind
        };
        let account_session = runtime
            .block_on(async move {
                if register_first {
                    mofo_account::register(&backend_url, &username, &password, &kind, pin.clone())
                        .await
                } else {
                    mofo_account::login(&backend_url, &username, &password, &kind, pin.clone())
                        .await
                }
            })
            .map_err(|error| EngineError::Io(error.to_string()))?;
        let session = AccountSession {
            account: AccountInfo {
                id: account_session.account.id,
                name: account_session.account.name,
                kind: account_session.account.kind,
            },
            backend_url: account_session.backend_url,
            token: account_session.token,
        };
        self.save_account(&session)?;
        let pin = self
            .inner
            .lock()
            .config
            .as_ref()
            .and_then(|config| config.server_cert_fingerprint.clone());
        let signal = SignalingClient::new_with_pin(&session.backend_url, pin.clone())
            .ok()
            .map(Arc::new);
        {
            let mut inner = self.inner.lock();
            if let Some(config) = inner.config.as_mut() {
                config.backend_url = Some(session.backend_url.clone());
            }
            if let Some(signal) = signal {
                inner.signal = Some(signal);
            }
            inner.account = Some(session.clone());
        }
        Ok(session)
    }

    /// 持久化账号会话。
    fn save_account(&self, session: &AccountSession) -> Result<(), EngineError> {
        let directory = data_dir();
        std::fs::create_dir_all(&directory)
            .map_err(|error| EngineError::Io(format!("创建数据目录失败: {error}")))?;
        let saved = PersistedAccount {
            id: session.account.id.clone(),
            name: session.account.name.clone(),
            kind: session.account.kind.clone(),
            backend_url: session.backend_url.clone(),
            token: session.token.clone(),
        };
        let text = serde_json::to_string_pretty(&saved)
            .map_err(|error| EngineError::Io(format!("序列化账号会话失败: {error}")))?;
        std::fs::write(directory.join("account.json"), text)
            .map_err(|error| EngineError::Io(format!("保存账号会话失败: {error}")))
    }

    /// 加载或生成用于 Sunshine 配对的客户端身份（持久化到数据目录）。
    fn pairing_identity(&self) -> Result<Arc<ClientIdentity>, EngineError> {
        if let Some(identity) = self.inner.lock().pairing_identity.clone() {
            return Ok(identity);
        }
        let directory = data_dir();
        std::fs::create_dir_all(&directory)
            .map_err(|error| EngineError::Io(format!("创建数据目录失败: {error}")))?;
        let cert_path = directory.join("pairing_identity.crt");
        let key_path = directory.join("pairing_identity.key");

        let identity = if cert_path.is_file() && key_path.is_file() {
            let cert = std::fs::read_to_string(&cert_path)
                .map_err(|error| EngineError::Io(format!("读取配对证书失败: {error}")))?;
            let key = std::fs::read_to_string(&key_path)
                .map_err(|error| EngineError::Io(format!("读取配对私钥失败: {error}")))?;
            ClientIdentity::from_pem(&cert, &key)
                .map_err(|error| EngineError::Pairing(error.to_string()))?
        } else {
            let identity = ClientIdentity::generate()
                .map_err(|error| EngineError::Pairing(error.to_string()))?;
            std::fs::write(&cert_path, identity.cert_pem())
                .map_err(|error| EngineError::Io(format!("保存配对证书失败: {error}")))?;
            std::fs::write(&key_path, identity.key_pem())
                .map_err(|error| EngineError::Io(format!("保存配对私钥失败: {error}")))?;
            identity
        };
        let identity = Arc::new(identity);
        self.inner.lock().pairing_identity = Some(Arc::clone(&identity));
        Ok(identity)
    }

    /// 取配对上下文（必要时从磁盘加载）。
    fn pairing_context(
        &self,
        host: &str,
    ) -> Result<(Arc<ClientIdentity>, PairedHost), EngineError> {
        let identity = self.pairing_identity()?;
        let mut inner = self.inner.lock();
        if inner.paired_hosts.is_empty() {
            let path = data_dir().join("paired.json");
            if let Ok(text) = std::fs::read_to_string(path) {
                if let Ok(saved) = serde_json::from_str::<HashMap<String, PersistedPairing>>(&text)
                {
                    for (host, entry) in saved {
                        inner.paired_hosts.insert(
                            host.clone(),
                            PairedHost {
                                host,
                                https_port: entry.https_port,
                                server_cert_pem: entry.server_cert_pem,
                                app_version: entry.app_version.clone(),
                                server_version: entry.server_version,
                            },
                        );
                    }
                }
            }
        }
        let paired = inner
            .paired_hosts
            .get(host)
            .cloned()
            .ok_or_else(|| EngineError::NotPaired(host.to_string()))?;
        Ok((identity, paired))
    }

    /// 将配对信息写入磁盘。
    fn save_paired(&self, inner: &EngineInner) -> Result<(), EngineError> {
        let directory = data_dir();
        std::fs::create_dir_all(&directory)
            .map_err(|error| EngineError::Io(format!("创建数据目录失败: {error}")))?;
        let saved: HashMap<String, PersistedPairing> = inner
            .paired_hosts
            .iter()
            .map(|(host, paired)| {
                (
                    host.clone(),
                    PersistedPairing {
                        https_port: paired.https_port,
                        server_cert_pem: paired.server_cert_pem.clone(),
                        app_version: paired.app_version.clone(),
                        server_version: paired.server_version.clone(),
                    },
                )
            })
            .collect();
        let text = serde_json::to_string_pretty(&saved)
            .map_err(|error| EngineError::Io(format!("序列化配对信息失败: {error}")))?;
        std::fs::write(directory.join("paired.json"), text)
            .map_err(|error| EngineError::Io(format!("保存配对信息失败: {error}")))
    }

    fn ensure_streaming(&self) -> Result<(), EngineError> {
        if self.inner.lock().stream.is_some() {
            Ok(())
        } else {
            Err(EngineError::Streaming("当前没有进行中的串流".to_string()))
        }
    }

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
        if let Some(mut stream) = inner.stream.take() {
            stream.stop.store(true, Ordering::SeqCst);
            if let Some(mut session) = stream.session.take() {
                session.stop();
            }
            if let Some(thread) = stream.decoder_thread.take() {
                let _ = thread.join();
            }
            if let Some(thread) = stream.event_thread.take() {
                let _ = thread.join();
            }
        }
        if let Some(host) = inner.host.take() {
            host.stop();
        }
        if let Some(sunshine) = inner.sunshine.take() {
            let _ = sunshine.stop();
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

/// 应用数据目录（Windows 为 %APPDATA%/MoFo，其他平台为临时目录）。
fn data_dir() -> PathBuf {
    std::env::var_os("APPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir)
        .join("MoFo")
}

/// 读取持久化账号会话。
fn load_account() -> Option<AccountSession> {
    let text = std::fs::read_to_string(data_dir().join("account.json")).ok()?;
    let saved: PersistedAccount = serde_json::from_str(&text).ok()?;
    Some(AccountSession {
        account: AccountInfo {
            id: saved.id,
            name: saved.name,
            kind: saved.kind,
        },
        backend_url: saved.backend_url,
        token: saved.token,
    })
}

/// 读取持久化设备名。
fn load_device_name() -> Option<String> {
    let text = std::fs::read_to_string(data_dir().join("device.json")).ok()?;
    let saved: PersistedDevice = serde_json::from_str(&text).ok()?;
    Some(saved.name)
}

/// 保存设备名。
fn save_device_name(name: &str) -> Result<bool, EngineError> {
    let directory = data_dir();
    std::fs::create_dir_all(&directory)
        .map_err(|error| EngineError::Io(format!("创建数据目录失败: {error}")))?;
    let text = serde_json::to_string_pretty(&PersistedDevice {
        name: name.to_string(),
    })
    .map_err(|error| EngineError::Io(format!("序列化设备名失败: {error}")))?;
    std::fs::write(directory.join("device.json"), text)
        .map_err(|error| EngineError::Io(format!("保存设备名失败: {error}")))?;
    Ok(true)
}

/// 从 URL 提取 host/port（仅用于延迟探测）。
fn parse_host_port(url: &str) -> Option<(String, u16)> {
    let (scheme, rest) = url.split_once("://")?;
    let authority = rest.split('/').next()?;
    let (host, port) = match authority.rsplit_once(':') {
        Some((host, port)) if port.chars().all(|item| item.is_ascii_digit()) => {
            (host, port.parse::<u16>().ok()?)
        }
        _ => (
            authority,
            if scheme.eq_ignore_ascii_case("https") {
                443
            } else {
                80
            },
        ),
    };
    Some((
        host.trim_start_matches('[')
            .trim_end_matches(']')
            .to_string(),
        port,
    ))
}

/// 将串流事件映射为 UI 可读的 (kind, message)。
fn describe_event(event: &SessionEvent) -> (String, String) {
    match event {
        SessionEvent::StageStarting(stage) => {
            ("stage-starting".to_string(), format!("阶段 {stage} 开始"))
        }
        SessionEvent::StageComplete(stage) => {
            ("stage-complete".to_string(), format!("阶段 {stage} 完成"))
        }
        SessionEvent::StageFailed(stage, error) => (
            "stage-failed".to_string(),
            format!("阶段 {stage} 失败（错误码 {error}）"),
        ),
        SessionEvent::Connected => ("connected".to_string(), "串流已连接".to_string()),
        SessionEvent::ConnectionStatus(status) => {
            ("status".to_string(), format!("连接状态 {status}"))
        }
        SessionEvent::Terminated(reason) => (
            "terminated".to_string(),
            format!("串流结束（原因 {reason}）"),
        ),
        SessionEvent::StartReturned(0) => ("stream-ready".to_string(), "串流已建立".to_string()),
        SessionEvent::StartReturned(code) => (
            "session-ended".to_string(),
            format!("会话启动失败（{code}）"),
        ),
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

    #[test]
    fn start_sunshine_rejects_missing_layout() {
        let engine = MofoEngine::new();
        let result =
            engine.start_sunshine("C:/definitely-missing-mofo-sunshine-dir".to_string(), 47989);
        assert!(result.is_err());
    }

    #[test]
    fn sunshine_status_defaults_to_stopped() {
        let engine = MofoEngine::new();
        assert_eq!(engine.sunshine_status(), "stopped");
    }

    #[test]
    fn parse_host_port_defaults_and_explicit() {
        assert_eq!(
            parse_host_port("https://example.com/api"),
            Some(("example.com".to_string(), 443))
        );
        assert_eq!(
            parse_host_port("http://127.0.0.1:8787"),
            Some(("127.0.0.1".to_string(), 8787))
        );
        assert!(parse_host_port("not-a-url").is_none());
    }

    #[test]
    fn set_device_name_validates_length() {
        let engine = MofoEngine::new();
        engine.init(test_config()).unwrap();
        assert!(engine.set_device_name("".to_string()).is_err());
        assert!(engine.set_device_name("a".repeat(33)).is_err());
    }

    #[test]
    fn tailscale_status_reflects_config() {
        let engine = MofoEngine::new();
        engine.init(test_config()).unwrap();
        let status = engine.tailscale_status();
        assert!(!status.configured);
        assert!(!status.running);
    }
}
