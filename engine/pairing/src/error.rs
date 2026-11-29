// SPDX-License-Identifier: AGPL-3.0-or-later

use thiserror::Error;

/// 配对/HTTP 错误。
#[derive(Debug, Error)]
pub enum PairingError {
    #[error("网络请求失败: {0}")]
    Http(String),
    #[error("服务器响应状态异常: {0}")]
    Status(u16),
    #[error("PIN 错误")]
    PinWrong,
    #[error("服务器正在配对中")]
    AlreadyInProgress,
    #[error("协议错误: {0}")]
    Protocol(String),
    #[error("证书错误: {0}")]
    Certificate(String),
    #[error("TLS 配置错误: {0}")]
    Tls(String),
}

impl From<reqwest::Error> for PairingError {
    fn from(value: reqwest::Error) -> Self {
        Self::Http(value.to_string())
    }
}
