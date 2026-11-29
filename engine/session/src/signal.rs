// SPDX-License-Identifier: AGPL-3.0-or-later
//! 信令 API 客户端：与 Chenova-Onexus `api/openapi.yaml` 对齐。
//!
//! - 注册：`POST /v0/register`（公钥为 base64，device_id 为 32 位指纹）
//! - 候选：`POST /v0/candidates`（srflx 使用后端回填的 observed_addr）
//! - 寻址：`POST /v0/address`
//! - 会话登记：`POST /v0/session`
//!
//! 自建后端默认自签名证书：配置指纹后使用钉扎校验，其余情况走标准 CA 校验。

use std::sync::{Arc, Mutex};
use std::time::Duration;

use ornova::types::{
    AddressRequest, AddressResponse, Candidate, CandidateType, CandidatesRequest,
    CandidatesResponse, RegisterRequest, RegisterResponse, SessionRequest, SessionResponse,
};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::CryptoProvider;
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use sha2::{Digest, Sha256};

use crate::error::SessionError;

/// 信令客户端（HTTPS + Bearer 票据）。
pub struct SignalingClient {
    base_url: String,
    http: reqwest::Client,
    ticket: Mutex<Option<String>>,
}

/// 构建后端 HTTP 客户端：强制 HTTPS（本机调试允许 http），可选自签证书指纹钉扎。
pub fn build_http_client(
    base_url: &str,
    cert_fingerprint: Option<String>,
) -> Result<reqwest::Client, SessionError> {
    let lowered = base_url.to_ascii_lowercase();
    let is_local =
        lowered.starts_with("http://127.0.0.1") || lowered.starts_with("http://localhost");
    if !lowered.starts_with("https://") && !is_local {
        return Err(SessionError::Signal(
            "后端必须使用 HTTPS（仅本机调试允许 http://127.0.0.1）".to_string(),
        ));
    }
    let builder = reqwest::Client::builder().timeout(Duration::from_secs(10));
    let builder = match cert_fingerprint {
        Some(pin) => {
            let pin = normalize_fingerprint(&pin)?;
            let provider = Arc::new(rustls::crypto::ring::default_provider());
            let config = rustls::ClientConfig::builder_with_provider(Arc::clone(&provider))
                .with_safe_default_protocol_versions()
                .map_err(|error| SessionError::Signal(format!("TLS 配置失败: {error}")))?
                .dangerous()
                .with_custom_certificate_verifier(Arc::new(PinnedCertVerifier { pin, provider }))
                .with_no_client_auth();
            builder.use_preconfigured_tls(config)
        }
        None => builder,
    };
    builder
        .build()
        .map_err(|error| SessionError::Signal(error.to_string()))
}

impl SignalingClient {
    pub fn new(base_url: impl Into<String>) -> Result<Self, SessionError> {
        Self::new_with_pin(base_url, None)
    }

    /// `cert_fingerprint` 非空时启用自签证书指纹钉扎（忽略冒号/大小写）。
    pub fn new_with_pin(
        base_url: impl Into<String>,
        cert_fingerprint: Option<String>,
    ) -> Result<Self, SessionError> {
        let base_url = base_url.into().trim_end_matches('/').to_string();
        let http = build_http_client(&base_url, cert_fingerprint)?;
        Ok(Self {
            base_url,
            http,
            ticket: Mutex::new(None),
        })
    }

    pub fn base_url(&self) -> &str {
        &self.base_url
    }

    /// 设备注册/续期，保存票据。`ed25519_pub_base64` 为 32 字节公钥的标准 base64。
    pub async fn register(
        &self,
        device_id: &str,
        ed25519_pub_base64: &str,
        name: Option<&str>,
        udp_port: u16,
    ) -> Result<RegisterResponse, SessionError> {
        let request = RegisterRequest {
            device_id: device_id.to_string(),
            ed25519_pub: ed25519_pub_base64.to_string(),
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

    /// 注册并上报本端候选（srflx 使用后端回填的 observed_addr）。
    pub async fn register_and_publish(
        &self,
        device_id: &str,
        ed25519_pub_base64: &str,
        name: Option<&str>,
        udp_port: u16,
    ) -> Result<RegisterResponse, SessionError> {
        let response = self
            .register(device_id, ed25519_pub_base64, name, udp_port)
            .await?;
        let ip = response
            .observed_addr
            .split(':')
            .next()
            .unwrap_or(&response.observed_addr)
            .to_string();
        let candidates = vec![Candidate {
            candidate_type: CandidateType::Srflx,
            ip,
            port: udp_port,
        }];
        self.submit_candidates(candidates).await?;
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

/// 规范化证书指纹：去掉冒号/空格/短横线，转小写，要求 64 位十六进制。
pub fn normalize_fingerprint(input: &str) -> Result<String, SessionError> {
    let normalized: String = input
        .chars()
        .filter(|character| !matches!(character, ':' | ' ' | '-'))
        .collect::<String>()
        .to_ascii_lowercase();
    if normalized.len() != 64
        || !normalized
            .chars()
            .all(|character| character.is_ascii_hexdigit())
    {
        return Err(SessionError::Signal(
            "证书指纹必须是 64 位十六进制（可带冒号分隔）".to_string(),
        ));
    }
    Ok(normalized)
}

/// 计算 DER 证书的 SHA-256 十六进制指纹。
pub fn certificate_fingerprint(der: &[u8]) -> String {
    let digest = Sha256::digest(der);
    let mut text = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write;
        let _ = write!(text, "{byte:02x}");
    }
    text
}

#[derive(Debug)]
struct PinnedCertVerifier {
    pin: String,
    provider: Arc<CryptoProvider>,
}

impl ServerCertVerifier for PinnedCertVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        let actual = certificate_fingerprint(end_entity.as_ref());
        if actual == self.pin {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::General(format!(
                "证书指纹不符：期望 {}，实际 {actual}",
                self.pin
            )))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::Engine as _;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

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
            device_id: "0123456789abcdef0123456789abcdef".to_string(),
            ed25519_pub: "abcd".to_string(),
            name: Some("老辰的笔记本".to_string()),
            udp_port: 47833,
        };
        let value = serde_json::to_value(&request).unwrap();
        assert_eq!(value["device_id"], "0123456789abcdef0123456789abcdef");
        assert_eq!(value["udp_port"], 47833);
        assert_eq!(value["name"], "老辰的笔记本");
    }

    #[test]
    fn public_key_base64_matches_openapi() {
        let encoded = base64::engine::general_purpose::STANDARD.encode([7u8; 32]);
        assert_eq!(encoded.len(), 44);
        assert_eq!(encoded, "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=");
    }

    #[test]
    fn fingerprint_normalization_accepts_colons() {
        let raw = "7C:2E:91:B4:5A:0D:E6:F8:2B:37:C1:95:40:DA:8F:6C:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF";
        let normalized = normalize_fingerprint(raw).unwrap();
        assert_eq!(normalized.len(), 64);
        assert!(normalized.starts_with("7c2e91b4"));
        assert!(normalize_fingerprint("abcd").is_err());
    }

    #[test]
    fn pinned_verifier_accepts_matching_certificate() {
        let der = b"test-certificate-der";
        let pin = certificate_fingerprint(der);
        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let verifier = PinnedCertVerifier { pin, provider };
        let certificate = CertificateDer::from(der.to_vec());
        let server_name = ServerName::try_from("home.chenlin.dev").unwrap();
        assert!(verifier
            .verify_server_cert(
                &certificate,
                &[],
                &server_name,
                &[],
                UnixTime::since_unix_epoch(Duration::from_secs(1_700_000_000)),
            )
            .is_ok());
        let wrong = PinnedCertVerifier {
            pin: "0".repeat(64),
            provider: Arc::new(rustls::crypto::ring::default_provider()),
        };
        assert!(wrong
            .verify_server_cert(
                &certificate,
                &[],
                &server_name,
                &[],
                UnixTime::since_unix_epoch(Duration::from_secs(1_700_000_000)),
            )
            .is_err());
    }

    #[tokio::test]
    async fn register_and_publish_matches_openapi() {
        let (base_url, handle) = spawn_mock_backend().await;
        let client = SignalingClient::new(&base_url).unwrap();
        let public_key = base64::engine::general_purpose::STANDARD.encode([7u8; 32]);
        let response = client
            .register_and_publish(
                "0123456789abcdef0123456789abcdef",
                &public_key,
                Some("测试设备"),
                47833,
            )
            .await
            .unwrap();
        assert_eq!(response.observed_addr, "203.0.113.7");

        let bodies = handle.await.unwrap();
        assert_eq!(bodies.len(), 2);
        let register: serde_json::Value = serde_json::from_str(&bodies[0]).unwrap();
        assert_eq!(register["ed25519_pub"], public_key);
        assert_eq!(register["udp_port"], 47833);
        let candidates: serde_json::Value = serde_json::from_str(&bodies[1]).unwrap();
        assert_eq!(candidates["candidates"][0]["type"], "srflx");
        assert_eq!(candidates["candidates"][0]["ip"], "203.0.113.7");
        assert_eq!(candidates["candidates"][0]["port"], 47833);
    }

    /// 极简 HTTP 后端：接受两次请求（register + candidates），返回固定 JSON。
    async fn spawn_mock_backend() -> (String, tokio::task::JoinHandle<Vec<String>>) {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let handle = tokio::spawn(async move {
            let mut bodies = Vec::new();
            for _ in 0..2 {
                let (mut socket, _) = listener.accept().await.unwrap();
                let mut buffer = Vec::new();
                let mut chunk = [0u8; 1024];
                let header_end = loop {
                    let read = socket.read(&mut chunk).await.unwrap();
                    buffer.extend_from_slice(&chunk[..read]);
                    if let Some(position) = find_bytes(&buffer, b"\r\n\r\n") {
                        break position + 4;
                    }
                };
                let head = String::from_utf8_lossy(&buffer[..header_end]).to_string();
                let content_length = head
                    .lines()
                    .find_map(|line| {
                        line.to_ascii_lowercase()
                            .strip_prefix("content-length:")
                            .map(|value| value.trim().parse::<usize>().unwrap_or(0))
                    })
                    .unwrap_or(0);
                while buffer.len() < header_end + content_length {
                    let read = socket.read(&mut chunk).await.unwrap();
                    buffer.extend_from_slice(&chunk[..read]);
                }
                let body =
                    String::from_utf8_lossy(&buffer[header_end..header_end + content_length])
                        .to_string();
                bodies.push(body);
                let response_body = if head.starts_with("POST /v0/register") {
                    r#"{"ticket":"test-ticket","expires_in":300,"observed_addr":"203.0.113.7","server_time":"2026-11-29T00:00:00Z"}"#
                } else {
                    r#"{"peer_candidates":[]}"#
                };
                let response = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    response_body.len(),
                    response_body
                );
                socket.write_all(response.as_bytes()).await.unwrap();
            }
            bodies
        });
        (format!("http://{address}"), handle)
    }

    fn find_bytes(haystack: &[u8], needle: &[u8]) -> Option<usize> {
        haystack
            .windows(needle.len())
            .position(|window| window == needle)
    }
}
