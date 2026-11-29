// SPDX-License-Identifier: AGPL-3.0-only
use oreach_mini_backend::Failure;
use serde::Serialize;

#[derive(Clone, Debug, thiserror::Error, Serialize)]
#[error("{code}: {message}")]
pub struct Error {
    pub code: String,
    pub message: String,
}

impl Error {
    pub fn new(code: &str, message: &str) -> Self {
        let mut message = message.to_owned();
        let mut end = message.len().min(512);
        while !message.is_char_boundary(end) {
            end -= 1;
        }
        message.truncate(end);
        Self {
            code: code.to_owned(),
            message,
        }
    }

    pub fn invalid(message: &str) -> Self {
        Self::new("invalid_input", message)
    }
    pub fn unavailable() -> Self {
        Self::new("unavailable", "引擎已关闭、连接已取消或会话不可用")
    }
    pub fn timeout() -> Self {
        Self::new("timeout", "等待对端响应超时")
    }
    pub fn io() -> Self {
        Self::new("io", "本地资源或网络操作失败")
    }
}

impl From<Failure> for Error {
    fn from(value: Failure) -> Self {
        match value {
            Failure::InvalidInput => Self::invalid("协议输入无效"),
            Failure::IdentityChanged => Self::new("identity_changed", "对端身份或签名验证失败"),
            Failure::InvitationExpired => Self::new("invitation_expired", "邀请已过期"),
            Failure::Timeout => Self::timeout(),
            Failure::Unavailable => Self::unavailable(),
            Failure::Unsupported => Self::new("unsupported", "对端协议版本或能力不受支持"),
            Failure::Io => Self::io(),
        }
    }
}

pub type Result<T> = std::result::Result<T, Error>;
