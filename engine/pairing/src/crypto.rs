// SPDX-License-Identifier: AGPL-3.0-or-later

use aes::cipher::{BlockDecrypt, BlockEncrypt, KeyInit};
use aes::Aes128;
use rand::RngCore;
use rsa::pkcs1v15::{Signature, SigningKey, VerifyingKey};
use rsa::signature::{SignatureEncoding, Signer, Verifier};
use rsa::{RsaPrivateKey, RsaPublicKey};
use sha1::Sha1;
use sha2::{Digest, Sha256};

use crate::error::PairingError;

/// 生成 N 字节随机数。
pub fn random_bytes<const N: usize>() -> [u8; N] {
    let mut bytes = [0u8; N];
    rand::rng().fill_bytes(&mut bytes);
    bytes
}

/// salt + pin 拼接。
pub fn salt_pin(salt: &[u8], pin: &str) -> Vec<u8> {
    let mut data = salt.to_vec();
    data.extend_from_slice(pin.as_bytes());
    data
}

/// 派生 AES-128 密钥：hash(salt + pin) 前 16 字节。
pub fn derive_aes_key(salt: &[u8], pin: &str, use_sha256: bool) -> [u8; 16] {
    let data = salt_pin(salt, pin);
    let digest = hash(&data, use_sha256);
    let mut key = [0u8; 16];
    key.copy_from_slice(&digest[..16]);
    key
}

/// SHA-256 / SHA-1 摘要。
pub fn hash(data: &[u8], use_sha256: bool) -> Vec<u8> {
    if use_sha256 {
        Sha256::digest(data).to_vec()
    } else {
        Sha1::digest(data).to_vec()
    }
}

/// 将摘要补齐/截断到 32 字节（moonlight 协议要求）。
pub fn pad_hash_to_32(hash: &[u8]) -> Vec<u8> {
    let mut padded = hash.to_vec();
    padded.resize(32, 0);
    padded
}

/// AES-128-ECB 加密（无填充，长度必须为 16 的倍数）。
pub fn aes_ecb_encrypt(key: &[u8; 16], data: &[u8]) -> Result<Vec<u8>, PairingError> {
    if !data.len().is_multiple_of(16) {
        return Err(PairingError::Protocol("AES 明文长度不是 16 的倍数".into()));
    }
    let cipher = Aes128::new(key.into());
    let mut out = data.to_vec();
    for block in out.chunks_exact_mut(16) {
        cipher.encrypt_block(block.into());
    }
    Ok(out)
}

/// AES-128-ECB 解密（无填充，长度必须为 16 的倍数）。
pub fn aes_ecb_decrypt(key: &[u8; 16], data: &[u8]) -> Result<Vec<u8>, PairingError> {
    if !data.len().is_multiple_of(16) {
        return Err(PairingError::Protocol("AES 密文长度不是 16 的倍数".into()));
    }
    let cipher = Aes128::new(key.into());
    let mut out = data.to_vec();
    for block in out.chunks_exact_mut(16) {
        cipher.decrypt_block(block.into());
    }
    Ok(out)
}

/// RSA PKCS#1 v1.5 + SHA-256 签名。
pub fn sign_sha256(key: &RsaPrivateKey, data: &[u8]) -> Vec<u8> {
    let signing_key = SigningKey::<Sha256>::new(key.clone());
    signing_key.sign(data).to_vec()
}

/// RSA PKCS#1 v1.5 + SHA-256 验签。
pub fn verify_sha256(key: &RsaPublicKey, data: &[u8], signature: &[u8]) -> bool {
    let verifying_key = VerifyingKey::<Sha256>::new(key.clone());
    Signature::try_from(signature)
        .map(|signature| verifying_key.verify(data, &signature).is_ok())
        .unwrap_or(false)
}

/// 证书 DER 的 SHA-256 指纹（十六进制）。
pub fn cert_fingerprint(der: &[u8]) -> String {
    hex::encode(Sha256::digest(der))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn aes_roundtrip() {
        let key = [7u8; 16];
        let plain = [3u8; 32];
        let encrypted = aes_ecb_encrypt(&key, &plain).unwrap();
        assert_ne!(encrypted, plain);
        assert_eq!(aes_ecb_decrypt(&key, &encrypted).unwrap(), plain);
    }

    #[test]
    fn derive_key_is_stable() {
        let salt = [1u8; 16];
        let key_a = derive_aes_key(&salt, "1234", true);
        let key_b = derive_aes_key(&salt, "1234", true);
        assert_eq!(key_a, key_b);
        assert_ne!(key_a, derive_aes_key(&salt, "1235", true));
    }

    #[test]
    fn pad_hash_fills_zero() {
        let padded = pad_hash_to_32(&[9u8; 20]);
        assert_eq!(padded.len(), 32);
        assert!(padded[20..].iter().all(|byte| *byte == 0));
    }
}
