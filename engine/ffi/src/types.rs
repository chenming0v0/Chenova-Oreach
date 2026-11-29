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
