// SPDX-License-Identifier: AGPL-3.0-or-later

//! FFI 错误类型。

/// 引擎对外错误，UniFFI 会映射为 Kotlin 异常。
#[derive(uniffi::Error, thiserror::Error, Debug)]
pub enum EngineError {
    #[error("引擎已初始化")]
    AlreadyInitialized,
    #[error("引擎未初始化")]
    NotInitialized,
    #[error("会话不存在: {0}")]
    SessionNotFound(String),
    #[error("隧道启动失败: {0}")]
    TunnelFailed(String),
    #[error("协议错误: {0}")]
    Protocol(String),
    #[error("会话错误: {0}")]
    Session(String),
    #[error("IO 错误: {0}")]
    Io(String),
    #[error("功能尚未实现: {0}")]
    NotImplemented(String),
}

impl From<std::io::Error> for EngineError {
    fn from(error: std::io::Error) -> Self {
        EngineError::Io(error.to_string())
    }
}
