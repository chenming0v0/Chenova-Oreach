// SPDX-License-Identifier: AGPL-3.0-or-later

use crate::api::{parse_major_version, DEFAULT_HTTPS_PORT, DEFAULT_HTTP_PORT};
use crate::crypto::{
    aes_ecb_decrypt, aes_ecb_encrypt, derive_aes_key, hash, pad_hash_to_32, random_bytes,
    sign_sha256, verify_sha256,
};
use crate::error::PairingError;
use crate::http::{get_pinned, get_plain, https_client};
use crate::identity::{
    cert_der_from_pem, certificate_signature, public_key_from_pem, ClientIdentity,
};
use crate::xml::{status_code, value, value_hex};

/// 生成 4 位配对 PIN（Sunshine 只接受 4 位数字）。
pub fn generate_pin() -> String {
    format!("{:04}", rand::random::<u16>() % 10_000)
}

/// 配对参数。
#[derive(Debug, Clone)]
pub struct PairOptions {
    pub host: String,
    pub http_port: u16,
    pub https_port: u16,
    pub pin: String,
    pub device_name: String,
}

impl PairOptions {
    pub fn new(host: impl Into<String>, pin: impl Into<String>) -> Self {
        Self {
            host: host.into(),
            http_port: DEFAULT_HTTP_PORT,
            https_port: DEFAULT_HTTPS_PORT,
            pin: pin.into(),
            device_name: "MoFo Remote".to_string(),
        }
    }
}

/// 已配对主机信息。
#[derive(Debug, Clone)]
pub struct PairedHost {
    pub host: String,
    pub https_port: u16,
    pub server_cert_pem: String,
    pub app_version: String,
    pub server_version: String,
}

impl PairedHost {
    pub fn server_cert_der(&self) -> Result<Vec<u8>, PairingError> {
        cert_der_from_pem(&self.server_cert_pem)
    }
}

/// 执行 5 阶段 Sunshine 配对。
pub fn pair(identity: &ClientIdentity, options: &PairOptions) -> Result<PairedHost, PairingError> {
    let pin = options.pin.trim();
    if pin.len() != 4 || !pin.chars().all(|character| character.is_ascii_digit()) {
        return Err(PairingError::Protocol("PIN 必须是 4 位数字".into()));
    }

    // 先取 serverinfo（HTTP，无需证书），确定哈希算法与版本。
    let info = crate::api::server_info_http(&options.host, options.http_port)?;
    let major = parse_major_version(&info.app_version);
    let use_sha256 = major >= 7;

    let identity_hex = identity.cert_hex();
    let salt: [u8; 16] = random_bytes();
    let aes_key = derive_aes_key(&salt, pin, use_sha256);
    let device_name = urlencoding::encode(&options.device_name);
    let unique_id = "0123456789ABCDEF";

    let base = format!("uniqueid={unique_id}&devicename={device_name}&updateState=1");

    // 阶段 1：获取服务器证书。
    let stage1 = get_plain(
        &options.host,
        options.http_port,
        "pair",
        &format!(
            "{base}&phrase=getservercert&salt={}&clientcert={identity_hex}",
            hex::encode(salt)
        ),
    )?;
    ensure_status(&stage1)?;
    ensure_paired(&stage1, "配对阶段 1")?;
    let server_cert_pem = value_hex(&stage1, "plaincert")
        .and_then(|bytes| String::from_utf8(bytes).ok())
        .ok_or_else(|| PairingError::Protocol("服务器未返回 plaincert".into()))?;
    let server_cert_der = cert_der_from_pem(&server_cert_pem)?;
    let server_public_key = public_key_from_pem(&server_cert_pem)?;
    let server_cert_signature = certificate_signature(&server_cert_der)?;

    // 阶段 2：加密客户端挑战。
    let client_challenge: [u8; 16] = random_bytes();
    let encrypted_challenge = aes_ecb_encrypt(&aes_key, &client_challenge)?;
    let stage2 = get_plain(
        &options.host,
        options.http_port,
        "pair",
        &format!(
            "{base}&clientchallenge={}",
            hex::encode(encrypted_challenge)
        ),
    )?;
    ensure_status(&stage2)?;
    ensure_paired(&stage2, "配对阶段 2")?;
    let challenge_response = value_hex(&stage2, "challengeresponse")
        .ok_or_else(|| PairingError::Protocol("缺少 challengeresponse".into()))?;
    let decrypted = aes_ecb_decrypt(&aes_key, &challenge_response)?;
    let hash_len = if use_sha256 { 32 } else { 20 };
    if decrypted.len() < hash_len + 16 {
        return Err(PairingError::Protocol("challengeresponse 长度异常".into()));
    }
    let server_response = decrypted[..hash_len].to_vec();
    let server_challenge = decrypted[hash_len..hash_len + 16].to_vec();

    // 阶段 3：回传客户端挑战响应的哈希。
    let client_secret: [u8; 16] = random_bytes();
    let mut challenge_input = Vec::new();
    challenge_input.extend_from_slice(&server_challenge);
    challenge_input.extend_from_slice(identity.cert_signature());
    challenge_input.extend_from_slice(&client_secret);
    let padded = pad_hash_to_32(&hash(&challenge_input, use_sha256));
    let encrypted_response = aes_ecb_encrypt(&aes_key, &padded)?;
    let stage3 = get_plain(
        &options.host,
        options.http_port,
        "pair",
        &format!(
            "{base}&serverchallengeresp={}",
            hex::encode(encrypted_response)
        ),
    )?;
    ensure_status(&stage3)?;
    ensure_paired(&stage3, "配对阶段 3")?;
    let pairing_secret = value_hex(&stage3, "pairingsecret")
        .ok_or_else(|| PairingError::Protocol("缺少 pairingsecret".into()))?;
    if pairing_secret.len() <= 16 {
        return Err(PairingError::Protocol("pairingsecret 长度异常".into()));
    }
    let server_secret = &pairing_secret[..16];
    let server_signature = &pairing_secret[16..];
    if !verify_sha256(&server_public_key, server_secret, server_signature) {
        return Err(PairingError::Certificate(
            "服务器签名校验失败（疑似 MITM）".into(),
        ));
    }

    let mut expected_input = Vec::new();
    expected_input.extend_from_slice(&client_challenge);
    expected_input.extend_from_slice(&server_cert_signature);
    expected_input.extend_from_slice(server_secret);
    if hash(&expected_input, use_sha256) != server_response {
        return Err(PairingError::PinWrong);
    }

    // 阶段 4：提交客户端配对密钥。
    let mut client_pairing_secret = client_secret.to_vec();
    client_pairing_secret.extend_from_slice(&sign_sha256(identity.private_key(), &client_secret));
    let stage4 = get_plain(
        &options.host,
        options.http_port,
        "pair",
        &format!(
            "{base}&clientpairingsecret={}",
            hex::encode(client_pairing_secret)
        ),
    )?;
    ensure_status(&stage4)?;
    if value(&stage4, "paired").as_deref() != Some("1") {
        return Err(PairingError::PinWrong);
    }

    // 阶段 5：HTTPS 确认配对（钉扎服务器证书）。
    // 未显式指定端口时，优先使用 serverinfo 返回的 HttpsPort。
    let https_port = if options.https_port == DEFAULT_HTTPS_PORT {
        info.https_port
    } else {
        options.https_port
    };
    let https = https_client(identity, server_cert_der)?;
    let stage5 = get_pinned(
        &https,
        &options.host,
        https_port,
        "pair",
        &format!("{base}&phrase=pairchallenge"),
    )?;
    ensure_status(&stage5)?;
    ensure_paired(&stage5, "配对阶段 5")?;

    Ok(PairedHost {
        host: options.host.clone(),
        https_port,
        server_cert_pem,
        app_version: info.app_version,
        server_version: info.gfe_version.unwrap_or_default(),
    })
}

fn ensure_status(xml: &str) -> Result<(), PairingError> {
    if let Some(status) = status_code(xml) {
        if status != 200 {
            return Err(PairingError::Status(status));
        }
    }
    Ok(())
}

fn ensure_paired(xml: &str, stage: &str) -> Result<(), PairingError> {
    match value(xml, "paired").as_deref() {
        Some("1") => Ok(()),
        Some("0") => Err(PairingError::Protocol(format!("{stage} 未通过"))),
        _ => Err(PairingError::Protocol(format!("{stage} 缺少 paired 字段"))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn options_default_ports() {
        let options = PairOptions::new("192.168.1.10", "1234");
        assert_eq!(options.http_port, 47989);
        assert_eq!(options.https_port, 47984);
    }
}
