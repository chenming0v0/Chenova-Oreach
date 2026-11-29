// SPDX-License-Identifier: AGPL-3.0-or-later

use rand_core::OsRng;
use rcgen::{
    CertificateParams, DistinguishedName, DnType, ExtendedKeyUsagePurpose, KeyPair,
    KeyUsagePurpose, PKCS_RSA_SHA256,
};
use rsa::pkcs8::{DecodePrivateKey, DecodePublicKey, EncodePrivateKey, LineEnding};
use rsa::RsaPrivateKey;
use x509_parser::prelude::*;

use crate::crypto::cert_fingerprint;
use crate::error::PairingError;

/// 客户端身份：RSA 2048 私钥 + 自签证书（PEM/DER）。
#[derive(Debug, Clone)]
pub struct ClientIdentity {
    private_key: RsaPrivateKey,
    key_pem: String,
    key_der: Vec<u8>,
    cert_pem: String,
    cert_der: Vec<u8>,
    cert_signature: Vec<u8>,
}

impl ClientIdentity {
    /// 生成新的 RSA 2048 身份（生产使用）。
    pub fn generate() -> Result<Self, PairingError> {
        Self::generate_with_bits(2048)
    }

    /// 指定密钥位数生成（测试用小位数加速）。
    pub fn generate_with_bits(bits: usize) -> Result<Self, PairingError> {
        let private_key = RsaPrivateKey::new(&mut OsRng, bits)
            .map_err(|error| PairingError::Certificate(format!("生成 RSA 密钥失败: {error}")))?;
        let key_pem = private_key
            .to_pkcs8_pem(LineEnding::LF)
            .map_err(|error| PairingError::Certificate(format!("导出私钥失败: {error}")))?
            .to_string();
        let key_der = private_key
            .to_pkcs8_der()
            .map_err(|error| PairingError::Certificate(format!("导出私钥 DER 失败: {error}")))?
            .as_bytes()
            .to_vec();

        let key_pair = KeyPair::from_pkcs8_pem_and_sign_algo(&key_pem, &PKCS_RSA_SHA256)
            .map_err(|error| PairingError::Certificate(format!("加载签名密钥失败: {error}")))?;

        let mut params = CertificateParams::default();
        let mut name = DistinguishedName::new();
        name.push(DnType::CommonName, "NVIDIA GameStream Client");
        params.distinguished_name = name;
        params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
        params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ClientAuth];

        let certificate = params
            .self_signed(&key_pair)
            .map_err(|error| PairingError::Certificate(format!("生成自签证书失败: {error}")))?;
        let cert_pem = certificate.pem();
        let cert_der = certificate.der().to_vec();
        let cert_signature = certificate_signature(&cert_der)?;

        Ok(Self {
            private_key,
            key_pem,
            key_der,
            cert_pem,
            cert_der,
            cert_signature,
        })
    }

    /// 从 PEM 证书与私钥加载身份。
    pub fn from_pem(cert_pem: &str, key_pem: &str) -> Result<Self, PairingError> {
        let private_key = RsaPrivateKey::from_pkcs8_pem(key_pem)
            .map_err(|error| PairingError::Certificate(format!("解析私钥失败: {error}")))?;
        let key_der = private_key
            .to_pkcs8_der()
            .map_err(|error| PairingError::Certificate(format!("导出私钥 DER 失败: {error}")))?
            .as_bytes()
            .to_vec();
        let (_, pem) = x509_parser::pem::parse_x509_pem(cert_pem.as_bytes())
            .map_err(|error| PairingError::Certificate(format!("解析证书 PEM 失败: {error}")))?;
        let cert_der = pem.contents.clone();
        let cert_signature = certificate_signature(&cert_der)?;
        Ok(Self {
            private_key,
            key_pem: key_pem.to_string(),
            key_der,
            cert_pem: cert_pem.to_string(),
            cert_der,
            cert_signature,
        })
    }

    pub fn private_key(&self) -> &RsaPrivateKey {
        &self.private_key
    }

    pub fn key_pem(&self) -> &str {
        &self.key_pem
    }

    pub fn key_der(&self) -> &[u8] {
        &self.key_der
    }

    pub fn cert_pem(&self) -> &str {
        &self.cert_pem
    }

    pub fn cert_der(&self) -> &[u8] {
        &self.cert_der
    }

    /// 证书自身的签名值（ASN.1 BIT STRING 内容），配对阶段参与哈希。
    pub fn cert_signature(&self) -> &[u8] {
        &self.cert_signature
    }

    /// PEM 文本的十六进制（配对请求的 clientcert 参数）。
    pub fn cert_hex(&self) -> String {
        hex::encode(self.cert_pem.as_bytes())
    }

    /// 证书 DER 的 SHA-256 指纹。
    pub fn fingerprint_hex(&self) -> String {
        cert_fingerprint(&self.cert_der)
    }
}

/// 提取证书签名值。
pub fn certificate_signature(cert_der: &[u8]) -> Result<Vec<u8>, PairingError> {
    let (_, certificate) = X509Certificate::from_der(cert_der)
        .map_err(|error| PairingError::Certificate(format!("解析证书 DER 失败: {error}")))?;
    Ok(certificate.signature_value.data.to_vec())
}

/// 从 PEM 证书提取 SPKI 公钥。
pub fn public_key_from_pem(cert_pem: &str) -> Result<rsa::RsaPublicKey, PairingError> {
    let (_, pem) = x509_parser::pem::parse_x509_pem(cert_pem.as_bytes())
        .map_err(|error| PairingError::Certificate(format!("解析服务器证书 PEM 失败: {error}")))?;
    let (_, certificate) = X509Certificate::from_der(&pem.contents)
        .map_err(|error| PairingError::Certificate(format!("解析服务器证书 DER 失败: {error}")))?;
    rsa::RsaPublicKey::from_public_key_der(certificate.public_key().raw)
        .map_err(|error| PairingError::Certificate(format!("解析服务器公钥失败: {error}")))
}

/// 从 PEM 证书取 DER。
pub fn cert_der_from_pem(cert_pem: &str) -> Result<Vec<u8>, PairingError> {
    let (_, pem) = x509_parser::pem::parse_x509_pem(cert_pem.as_bytes())
        .map_err(|error| PairingError::Certificate(format!("解析证书 PEM 失败: {error}")))?;
    Ok(pem.contents)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::{sign_sha256, verify_sha256};

    #[test]
    fn generate_identity_and_sign() {
        let identity = ClientIdentity::generate().unwrap();
        assert!(identity.cert_pem().contains("BEGIN CERTIFICATE"));
        assert_eq!(identity.cert_signature().len(), 256);
        assert_eq!(identity.cert_hex().len(), identity.cert_pem().len() * 2);

        let message = b"mofo pairing secret";
        let signature = sign_sha256(identity.private_key(), message);
        let public = rsa::RsaPublicKey::from(identity.private_key());
        assert!(verify_sha256(&public, message, &signature));
        assert!(!verify_sha256(&public, b"tampered", &signature));
    }
}
