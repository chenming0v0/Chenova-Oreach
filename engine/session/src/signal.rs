// SPDX-License-Identifier: AGPL-3.0-or-later
//! 信令 API 客户端：与 Chenova-Onexus `api/openapi.yaml` 对齐。

use std::sync::Mutex;
use std::time::Duration;

use ornova::types::{
    AddressRequest, AddressResponse, Candidate, CandidatesRequest, CandidatesResponse,
    RegisterRequest, RegisterResponse, SessionRequest, SessionResponse,
};

use crate::error::SessionError;

/// 信令客户端（HTTPS + Bearer 票据）。
pub struct SignalingClient {
    base_url: String,
    http: reqwest::Client,
    ticket: Mutex<Option<String>>,
}

impl SignalingClient {
    pub fn new(base_url: impl Into<String>) -> Result<Self, SessionError> {
        let base_url = base_url.into().trim_end_matches('/').to_string();
        let lowered = base_url.to_ascii_lowercase();
        let is_local =
            lowered.starts_with("http://127.0.0.1") || lowered.starts_with("http://localhost");
        if !lowered.starts_with("https://") && !is_local {
            return Err(SessionError::Signal(
                "后端必须使用 HTTPS（仅本机调试允许 http://127.0.0.1）".to_string(),
            ));
        }
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(10))
            .build()
            .map_err(|error| SessionError::Signal(error.to_string()))?;
        Ok(Self {
            base_url,
            http,
            ticket: Mutex::new(None),
        })
    }

    pub fn base_url(&self) -> &str {
        &self.base_url
    }

    /// 设备注册/续期，保存票据。
    pub async fn register(
        &self,
        device_id: &str,
        ed25519_pub_hex: &str,
        name: Option<&str>,
        udp_port: u16,
    ) -> Result<RegisterResponse, SessionError> {
        let request = RegisterRequest {
            device_id: device_id.to_string(),
            ed25519_pub: ed25519_pub_hex.to_string(),
            name: name.map(ToString::to_string),
            udp_port,
        };
        let response: RegisterResponse = self.post("/v0/register", &request, false).await?;
        *self
            .ticket
            .lock()
            .map_err(|_| SessionError::Signal("票据锁 poisoned".to_string()))? =
            Some(response.ticket.clone());
        Ok(response)
    }

    /// 查询对端地址。
    pub async fn lookup(&self, target_device_id: &str) -> Result<AddressResponse, SessionError> {
        let request = AddressRequest {
            target_device_id: target_device_id.to_string(),
        };
        self.post("/v0/address", &request, true).await
    }

    /// 上报本端候选，返回对端已就绪候选。
    pub async fn submit_candidates(
        &self,
        candidates: Vec<Candidate>,
    ) -> Result<CandidatesResponse, SessionError> {
        let request = CandidatesRequest { candidates };
        self.post("/v0/candidates", &request, true).await
    }

    /// 会话登记。
    pub async fn create_session(
        &self,
        target_device_id: &str,
        local_candidates: Vec<Candidate>,
    ) -> Result<SessionResponse, SessionError> {
        let request = SessionRequest {
            target_device_id: target_device_id.to_string(),
            local_candidates,
        };
        self.post("/v0/session", &request, true).await
    }

    async fn post<T: serde::Serialize, R: serde::de::DeserializeOwned>(
        &self,
        path: &str,
        body: &T,
        authorized: bool,
    ) -> Result<R, SessionError> {
        let url = format!("{}{}", self.base_url, path);
        let mut request = self.http.post(&url).json(body);
        if authorized {
            let ticket = self
                .ticket
                .lock()
                .map_err(|_| SessionError::Signal("票据锁 poisoned".to_string()))?
                .clone()
                .ok_or_else(|| SessionError::Signal("尚未注册，缺少票据".to_string()))?;
            request = request.header("Authorization", format!("Bearer {ticket}"));
        }
        let response = request
            .send()
            .await
            .map_err(|error| SessionError::Signal(format!("请求 {url} 失败: {error}")))?;
        let status = response.status();
        if !status.is_success() {
            let text = response.text().await.unwrap_or_default();
            return Err(SessionError::Signal(format!(
                "信令 {path} 返回 {status}: {text}"
            )));
        }
        response
            .json::<R>()
            .await
            .map_err(|error| SessionError::Signal(format!("解析 {path} 响应失败: {error}")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_plaintext_backend() {
        assert!(SignalingClient::new("http://example.com").is_err());
        assert!(SignalingClient::new("http://127.0.0.1:8787").is_ok());
        assert!(SignalingClient::new("https://home.chenlin.dev/").is_ok());
    }

    #[test]
    fn base_url_trims_trailing_slash() {
        let client = SignalingClient::new("https://home.chenlin.dev/").unwrap();
        assert_eq!(client.base_url(), "https://home.chenlin.dev");
    }

    #[test]
    fn request_body_serializes_per_openapi() {
        let request = RegisterRequest {
            device_id: "device-a".to_string(),
            ed25519_pub: "abcd".to_string(),
            name: Some("老辰的笔记本".to_string()),
            udp_port: 47833,
        };
        let value = serde_json::to_value(&request).unwrap();
        assert_eq!(value["device_id"], "device-a");
        assert_eq!(value["udp_port"], 47833);
        assert_eq!(value["name"], "老辰的笔记本");
    }
}
