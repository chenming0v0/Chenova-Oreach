// SPDX-License-Identifier: AGPL-3.0-or-later

//! FFI 对外数据类型。

/// 发现到的设备信息。
#[derive(uniffi::Record, Debug, Clone)]
pub struct DeviceInfo {
    /// Ed25519 公钥指纹（SHA-256 前 16 字节 hex），设备身份标识
    pub fingerprint: String,
    pub name: String,
    /// 来源："lan-beacon" | "lan-ack" | "tailnet" | "relay"
    pub source: String,
}

/// 引擎初始化配置。
#[derive(uniffi::Record, Debug, Clone)]
pub struct EngineConfig {
    pub device_name: String,
    /// 公益/自建后端 URL；None 表示纯局域网模式
    pub backend_url: Option<String>,
    /// Tailscale auth key；None 表示不使用 Tailnet 路径
    pub tailscale_auth_key: Option<String>,
    /// `.ornkey` 身份密钥文件路径；None 表示使用临时身份
    pub key_path: Option<String>,
    /// 自建后端自签证书的 SHA-256 指纹（hex，可带冒号）；None 表示标准 CA 校验
    pub server_cert_fingerprint: Option<String>,
}

/// 引擎运行状态。
#[derive(uniffi::Enum, Debug, Clone)]
pub enum EngineStatus {
    Idle,
    Discovering,
    Connecting { peer: String },
    Connected { peer: String },
    Hosting,
    Error { message: String },
}

/// 已配对的 Sunshine 主机信息。
#[derive(uniffi::Record, Debug, Clone)]
pub struct PairedHostInfo {
    /// 服务器证书 PEM（用于后续串流阶段的 TLS 校验）
    pub server_cert_pem: String,
    /// Sunshine / GameStream 版本字符串
    pub server_version: String,
    /// HTTPS API 端口
    pub https_port: u16,
}

/// Sunshine 应用条目。
#[derive(uniffi::Record, Debug, Clone)]
pub struct AppInfo {
    pub id: String,
    pub title: String,
}

/// 待批准的 Sunshine 配对请求。
#[derive(uniffi::Record, Debug, Clone)]
pub struct PendingPairingInfo {
    pub id: String,
    pub name: String,
    pub address: String,
}

/// 已登录的账号信息。
#[derive(uniffi::Record, Debug, Clone)]
pub struct AccountInfo {
    pub id: String,
    pub name: String,
    /// "official" | "self"
    pub kind: String,
}

/// 账号登录会话。
#[derive(uniffi::Record, Debug, Clone)]
pub struct AccountSession {
    pub account: AccountInfo,
    pub backend_url: String,
    pub token: String,
}

/// Tailscale 登录/运行状态。
#[derive(uniffi::Record, Debug, Clone)]
pub struct TailscaleStatus {
    pub configured: bool,
    pub running: bool,
    pub tailnet_ip: Option<String>,
}

/// 串流帧与事件接收器（Kotlin 侧实现）。
#[uniffi::export(with_foreign)]
pub trait FrameSink: Send + Sync {
    /// 一帧 RGBA8 画面。
    fn on_frame(&self, width: u32, height: u32, rgba: Vec<u8>);
    /// 串流事件：kind 如 connecting/connected/terminated/decode-error。
    fn on_stream_event(&self, kind: String, message: String);
}
