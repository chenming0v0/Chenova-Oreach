// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sunshine Web API 客户端（PIN 列表与配对批准）。

use std::time::Duration;

use serde::{Deserialize, Serialize};

use crate::config::WEB_PORT;
use crate::error::SunshineError;

/// 待批准的配对请求。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingPairing {
    pub id: String,
    pub name: String,
    pub address: String,
}

#[derive(Debug, Deserialize)]
struct PairingsResponse {
    pairings: Vec<PendingPairing>,
}

#[derive(Debug, Serialize)]
struct ApproveRequest<'a> {
    pairing_id: &'a str,
    pin: &'a str,
    name: &'a str,
}

#[derive(Debug, Deserialize)]
struct StatusResponse {
    status: bool,
}

/// 解析 PIN 列表响应。
pub fn parse_pairings(json: &str) -> Result<Vec<PendingPairing>, SunshineError> {
    let response: PairingsResponse = serde_json::from_str(json)
        .map_err(|error| SunshineError::Http(format!("PIN 列表解析失败: {error}")))?;
    Ok(response.pairings)
}

/// 查询待批准配对。
pub async fn pending_pairings(
    username: &str,
    password: &str,
) -> Result<Vec<PendingPairing>, SunshineError> {
    let url = format!("https://127.0.0.1:{WEB_PORT}/api/pin");
    let response = reqwest::Client::builder()
        .danger_accept_invalid_certs(true)
        .timeout(Duration::from_secs(3))
        .build()
        .map_err(|error| SunshineError::Http(format!("构建 HTTP 客户端失败: {error}")))?
        .get(url)
        .basic_auth(username, Some(password))
        .send()
        .await
        .map_err(|error| SunshineError::Http(format!("请求 PIN 列表失败: {error}")))?;

    if !response.status().is_success() {
        return Err(SunshineError::Http(format!(
            "PIN 列表返回 HTTP {}",
            response.status()
        )));
    }
    let text = response
        .text()
        .await
        .map_err(|error| SunshineError::Http(format!("读取 PIN 列表失败: {error}")))?;
    parse_pairings(&text).map_err(|error| {
        let preview: String = text.chars().take(120).collect();
        SunshineError::Http(format!("{error}（响应预览: {preview:?}）"))
    })
}

/// 批准配对。
pub async fn approve_pairing(
    username: &str,
    password: &str,
    pairing_id: &str,
    pin: &str,
    name: &str,
) -> Result<bool, SunshineError> {
    let url = format!("https://127.0.0.1:{WEB_PORT}/api/pin");
    let response = reqwest::Client::builder()
        .danger_accept_invalid_certs(true)
        .timeout(Duration::from_secs(5))
        .build()
        .map_err(|error| SunshineError::Http(format!("构建 HTTP 客户端失败: {error}")))?
        .post(url)
        .basic_auth(username, Some(password))
        .json(&ApproveRequest {
            pairing_id,
            pin,
            name,
        })
        .send()
        .await
        .map_err(|error| SunshineError::Http(format!("批准配对失败: {error}")))?;

    if !response.status().is_success() {
        return Err(SunshineError::Http(format!(
            "批准配对返回 HTTP {}",
            response.status()
        )));
    }
    let text = response
        .text()
        .await
        .map_err(|error| SunshineError::Http(format!("读取批准结果失败: {error}")))?;
    let status: StatusResponse = serde_json::from_str(&text)
        .map_err(|error| SunshineError::Http(format!("批准结果解析失败: {error}")))?;
    Ok(status.status)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_pairings_response() {
        let json = r#"{"pairings":[{"id":"0123456789abcdef0123456789abcdef","name":"客厅","address":"192.168.1.10"}]}"#;
        let pairings = parse_pairings(json).unwrap();
        assert_eq!(pairings.len(), 1);
        assert_eq!(pairings[0].name, "客厅");
    }

    #[test]
    fn parse_empty_pairings() {
        let pairings = parse_pairings(r#"{"pairings":[]}"#).unwrap();
        assert!(pairings.is_empty());
    }
}
