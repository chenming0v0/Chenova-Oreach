// SPDX-License-Identifier: AGPL-3.0-or-later
//! 会话层错误。

#[derive(Debug, thiserror::Error)]
pub enum SessionError {
    #[error("隧道错误: {0}")]
    Tunnel(#[from] mofo_tunnel::TunnelError),
    #[error("协议错误: {0}")]
    Protocol(#[from] ornova::Error),
    #[error("握手超时")]
    HandshakeTimeout,
    #[error("对端指纹不符：期望 {expected}，实际 {actual}")]
    FingerprintMismatch { expected: String, actual: String },
    #[error("会话已关闭")]
    Closed,
    #[error("信令错误: {0}")]
    Signal(String),
    #[error("IO 错误: {0}")]
    Io(String),
    #[error("会话尚未建立")]
    NotEstablished,
}
