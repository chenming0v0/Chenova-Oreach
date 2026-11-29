// SPDX-License-Identifier: AGPL-3.0-or-later

use std::sync::Arc;
use std::time::Duration;

use reqwest::blocking::{Client, ClientBuilder};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName};
use rustls::{DigitallySignedStruct, SignatureScheme};

use crate::error::PairingError;
use crate::identity::ClientIdentity;

pub const TIMEOUT: Duration = Duration::from_secs(5);

/// 普通 HTTP GET（配对前 4 阶段，无 TLS）。
pub fn get_plain(host: &str, port: u16, path: &str, query: &str) -> Result<String, PairingError> {
    let url = if query.is_empty() {
        format!("http://{host}:{port}/{path}")
    } else {
        format!("http://{host}:{port}/{path}?{query}")
    };
    let client = ClientBuilder::new()
        .timeout(TIMEOUT)
        .no_proxy()
        .build()
        .map_err(PairingError::from)?;
    let response = client.get(url).send().map_err(PairingError::from)?;
    let status = response.status().as_u16();
    let body = response.text().map_err(PairingError::from)?;
    if status != 200 {
        return Err(PairingError::Status(status));
    }
    Ok(body)
}

/// 构造钉扎服务器证书 + 客户端证书的 HTTPS 客户端。
pub fn https_client(
    identity: &ClientIdentity,
    server_cert_der: Vec<u8>,
) -> Result<Client, PairingError> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let verifier = Arc::new(PinnedServerVerifier {
        expected: server_cert_der,
        provider: provider.clone(),
    });
    let builder = rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|error| PairingError::Tls(error.to_string()))?
        .dangerous()
        .with_custom_certificate_verifier(verifier);

    let cert_chain = vec![CertificateDer::from(identity.cert_der().to_vec())];
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(identity.key_der().to_vec()));
    let mut tls = builder
        .with_client_auth_cert(cert_chain, key)
        .map_err(|error| PairingError::Tls(error.to_string()))?;
    tls.alpn_protocols = vec![b"http/1.1".to_vec()];
    // Sunshine 的客户端证书校验发生在每次握手；禁用会话恢复，确保每个连接都重新出示客户端证书。
    tls.resumption = rustls::client::Resumption::disabled();

    ClientBuilder::new()
        .use_preconfigured_tls(tls)
        .timeout(TIMEOUT)
        // Sunshine 每个响应后关闭连接，禁用连接池避免复用已关闭的 keep-alive 连接。
        .pool_max_idle_per_host(0)
        .no_proxy()
        .build()
        .map_err(PairingError::from)
}

/// 使用钉扎客户端执行 HTTPS GET。
pub fn get_pinned(
    client: &Client,
    host: &str,
    port: u16,
    path: &str,
    query: &str,
) -> Result<String, PairingError> {
    let url = if query.is_empty() {
        format!("https://{host}:{port}/{path}")
    } else {
        format!("https://{host}:{port}/{path}?{query}")
    };
    let response = match client.get(&url).send() {
        Ok(response) => response,
        Err(_) => client.get(&url).send().map_err(PairingError::from)?,
    };
    let status = response.status().as_u16();
    let body = response.text().map_err(PairingError::from)?;
    if status != 200 {
        return Err(PairingError::Status(status));
    }
    Ok(body)
}

/// 只信任固定服务器证书（忽略主机名），并继续校验证书链签名算法。
#[derive(Debug)]
struct PinnedServerVerifier {
    expected: Vec<u8>,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl ServerCertVerifier for PinnedServerVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: rustls::pki_types::UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        if end_entity.as_ref() == self.expected.as_slice() {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::General("服务器证书与配对结果不一致".into()))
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
