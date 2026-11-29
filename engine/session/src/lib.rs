// SPDX-License-Identifier: AGPL-3.0-or-later
//! 辰转星会话层：在真实 UDP（系统 socket 或 tailnet netstack）上驱动
//! Ornova 握手、加密数据与心跳。

pub mod client;
pub mod error;
pub mod host;
pub mod signal;

pub use client::ClientSession;
pub use error::SessionError;
pub use host::{HostHandle, HostSession};
pub use signal::{build_http_client, SignalingClient};

/// 会话 UDP 端口（与 mini-backend beacon 的 `port` 字段一致）。
pub const SESSION_PORT: u16 = 47833;

/// 握手总超时。
pub const HANDSHAKE_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(12);

/// 单次接收缓冲上限（协议载荷上限 + 报文头）。
pub const MAX_DATAGRAM: usize = 2048;

/// 16 字节指纹转 32 位小写 hex。
pub fn fingerprint_hex(fingerprint: &[u8; 16]) -> String {
    use std::fmt::Write;
    let mut text = String::with_capacity(32);
    for byte in fingerprint {
        let _ = write!(text, "{byte:02x}");
    }
    text
}
