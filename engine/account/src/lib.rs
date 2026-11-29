// SPDX-License-Identifier: AGPL-3.0-or-later

//! Onexus 账号 API 客户端：注册、登录、设备绑定。
//!
//! 与 `Chenova-Onexus/api/openapi.yaml` 的 `/v1/account/*` 对齐；
//! HTTPS 强制，仅本机调试允许 http://127.0.0.1。

use serde::{Deserialize, Serialize};
use thiserror::Error;

/// 账号信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AccountInfo {
    pub id: String,
    pub name: String,
    /// "official" | "self"
    pub kind: String,
}

/// 登录会话。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AccountSession {
    pub account: AccountInfo,
    pub backend_url: String,
    pub token: String,
}

/// 账号客户端错误。
#[derive(Debug, Error)]
pub enum AccountError {
    #[error("后端地址无效: {0}")]
    InvalidUrl(String),
    #[error("网络请求失败: {0}")]
    Http(String),
    #[error("服务端返回错误（HTTP {status}）: {body}")]
    Server { status: u16, body: String },
    #[error("响应解析失败: {0}")]
    Parse(String),
}

/// 规范化并校验后端地址。
pub fn normalize_base_url(url: &str) -> Result<String, AccountError> {
    let base = url.trim().trim_end_matches('/').to_string();
    let lowered = base.to_ascii_lowercase();
    let is_local =
        lowered.starts_with("http://127.0.0.1") || lowered.starts_with("http://localhost");
    if !lowered.starts_with("https://") && !is_local {
        return Err(AccountError::InvalidUrl(
            "后端必须使用 HTTPS（仅本机调试允许 http://127.0.0.1）".to_string(),
        ));
    }
    Ok(base)
}

async fn login_with_client(
    http: &reqwest::Client,
    base: &str,
    username: &str,
    password: &str,
    kind: &str,
) -> Result<AccountSession, AccountError> {
    let response = http
        .post(format!("{base}/v1/account/login"))
        .json(&serde_json::json!({ "username": username, "password": password }))
        .send()
        .await
        .map_err(|error| AccountError::Http(error.to_string()))?;
    let status = response.status();
    let body = response
        .text()
        .await
        .map_err(|error| AccountError::Http(error.to_string()))?;
    if !status.is_success() {
        return Err(AccountError::Server {
            status: status.as_u16(),
            body: body.chars().take(200).collect(),
        });
    }
    let value: serde_json::Value =
        serde_json::from_str(&body).map_err(|error| AccountError::Parse(error.to_string()))?;
    let account_id = value
        .get("account_id")
        .and_then(|item| item.as_str())
        .ok_or_else(|| AccountError::Parse("登录响应缺少 account_id".to_string()))?;
    let token = value
        .get("session_token")
        .and_then(|item| item.as_str())
        .ok_or_else(|| AccountError::Parse("登录响应缺少 session_token".to_string()))?;
    Ok(AccountSession {
        account: AccountInfo {
            id: account_id.to_string(),
            name: username.to_string(),
            kind: kind.to_string(),
        },
        backend_url: base.to_string(),
        token: token.to_string(),
    })
}

/// 登录账号。
pub async fn login(
    backend_url: &str,
    username: &str,
    password: &str,
    kind: &str,
    cert_fingerprint: Option<String>,
) -> Result<AccountSession, AccountError> {
    if username.trim().is_empty() || password.is_empty() {
        return Err(AccountError::InvalidUrl("账号和密码不能为空".to_string()));
    }
    let base = normalize_base_url(backend_url)?;
    let http = mofo_session::build_http_client(&base, cert_fingerprint)
        .map_err(|error| AccountError::Http(error.to_string()))?;
    login_with_client(&http, &base, username, password, kind).await
}

/// 注册并登录账号（注册已存在时直接登录）。
pub async fn register(
    backend_url: &str,
    username: &str,
    password: &str,
    kind: &str,
    cert_fingerprint: Option<String>,
) -> Result<AccountSession, AccountError> {
    if username.trim().is_empty() || password.is_empty() {
        return Err(AccountError::InvalidUrl("账号和密码不能为空".to_string()));
    }
    let base = normalize_base_url(backend_url)?;
    let http = mofo_session::build_http_client(&base, cert_fingerprint)
        .map_err(|error| AccountError::Http(error.to_string()))?;
    let response = http
        .post(format!("{base}/v1/account/register"))
        .json(&serde_json::json!({ "username": username, "password": password }))
        .send()
        .await
        .map_err(|error| AccountError::Http(error.to_string()))?;
    if !response.status().is_success() {
        let status = response.status();
        let body = response.text().await.unwrap_or_default();
        if status.as_u16() != 409 {
            return Err(AccountError::Server {
                status: status.as_u16(),
                body: body.chars().take(200).collect(),
            });
        }
    }
    login_with_client(&http, &base, username, password, kind).await
}

/// 绑定设备到账号。
pub async fn bind_device(
    backend_url: &str,
    token: &str,
    device_id: &str,
    cert_fingerprint: Option<String>,
) -> Result<(), AccountError> {
    let base = normalize_base_url(backend_url)?;
    let http = mofo_session::build_http_client(&base, cert_fingerprint)
        .map_err(|error| AccountError::Http(error.to_string()))?;
    let response = http
        .post(format!("{base}/v1/account/devices"))
        .bearer_auth(token)
        .json(&serde_json::json!({ "device_id": device_id }))
        .send()
        .await
        .map_err(|error| AccountError::Http(error.to_string()))?;
    if !response.status().is_success() {
        let status = response.status();
        let body = response.text().await.unwrap_or_default();
        return Err(AccountError::Server {
            status: status.as_u16(),
            body: body.chars().take(200).collect(),
        });
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_rules() {
        assert!(normalize_base_url("https://example.com/").unwrap() == "https://example.com");
        assert!(normalize_base_url("http://127.0.0.1:47991").is_ok());
        assert!(normalize_base_url("http://example.com").is_err());
    }
}
