// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sunshine 宿主管家错误类型。

use thiserror::Error;

/// 宿主管家错误。
#[derive(Debug, Error)]
pub enum SunshineError {
    /// 便携目录缺少必需文件。
    #[error("Sunshine 便携目录不完整: {0}")]
    LayoutMissing(String),
    /// 文件或进程 IO 错误。
    #[error("Sunshine IO 错误: {0}")]
    Io(#[from] std::io::Error),
    /// 未配置 Web 管理凭据。
    #[error("未配置 Sunshine Web 管理凭据")]
    CredentialsMissing,
    /// Web API 请求失败。
    #[error("Sunshine Web API 错误: {0}")]
    Http(String),
    /// 进程操作失败。
    #[error("Sunshine 进程错误: {0}")]
    Process(String),
    /// 等待 Web 端口超时。
    #[error("等待 Sunshine Web 端口 {0} 超时")]
    PortTimeout(u16),
}
