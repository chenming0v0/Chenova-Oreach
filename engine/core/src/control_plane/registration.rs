// SPDX-License-Identifier: AGPL-3.0-only
use super::{decode, hex_bytes, number, text};
use crate::{Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ed25519_dalek::{pkcs8::DecodePrivateKey, Signer, SigningKey};
use ornova::Identity;
use serde_json::Value;
use zeroize::Zeroizing;

pub(super) fn proof(
    identity: &Identity,
    challenge: &Value,
    origin: &str,
    instance: &str,
    account: &str,
    now: u64,
) -> Result<String> {
    let expires = number(challenge, "expires_at")?;
    if expires <= now || expires > now + 60 {
        return Err(Error::new(
            "challenge_expired",
            "登记挑战不在本机允许的60秒窗口内",
        ));
    }
    if text(challenge, "normalized_https_origin")? != origin
        || text(challenge, "server_instance_id")? != instance
        || text(challenge, "account_subject")? != account
        || text(challenge, "device_id")? != identity.device_id()
        || text(&challenge["identity_key"], "algorithm")? != "Ed25519"
        || decode::<32>(text(&challenge["identity_key"], "public_key")?)? != identity.public_key()
    {
        return Err(Error::new(
            "identity_changed",
            "登记挑战的服务器、账号或设备绑定不一致",
        ));
    }
    let mut input = b"ornova/register/v0\0".to_vec();
    input.extend_from_slice(&hex_bytes::<16>(instance)?);
    for value in [origin, account] {
        let len = u16::try_from(value.len()).map_err(|_| Error::invalid("登记字段过长"))?;
        input.extend_from_slice(&len.to_be_bytes());
        input.extend_from_slice(value.as_bytes());
    }
    input.extend_from_slice(&hex_bytes::<16>(text(challenge, "challenge_id")?)?);
    input.extend_from_slice(&decode::<32>(text(challenge, "nonce")?)?);
    input.extend_from_slice(&expires.to_be_bytes());
    input.extend_from_slice(&hex_bytes::<32>(&identity.device_id())?);
    input.extend_from_slice(&identity.public_key());
    if URL_SAFE_NO_PAD.encode(&input) != text(challenge, "signing_input")? {
        return Err(Error::new(
            "identity_changed",
            "登记签名原文与本机重建内容不一致",
        ));
    }
    // 私钥只在完成全部绑定校验后短时导入；该函数不接受任意待签名消息。
    let pem = Zeroizing::new(identity.to_pkcs8_pem().map_err(|_| Error::io())?);
    // dalek 的 zeroize feature 在 SigningKey::drop 中清除密钥。
    let key = SigningKey::from_pkcs8_pem(&pem).map_err(|_| Error::io())?;
    if key.verifying_key().to_bytes() != identity.public_key() {
        return Err(Error::io());
    }
    Ok(URL_SAFE_NO_PAD.encode(key.sign(&input).to_bytes()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    fn challenge(identity: &Identity) -> Value {
        let origin = "https://localhost";
        let instance = "11".repeat(16);
        let account = "22".repeat(16);
        let mut v = json!({"normalized_https_origin":origin,"server_instance_id":instance,
            "account_subject":account,"challenge_id":"33".repeat(16),"nonce":URL_SAFE_NO_PAD.encode([4;32]),
            "expires_at":1050,"device_id":identity.device_id(),"identity_key":{"algorithm":"Ed25519","public_key":URL_SAFE_NO_PAD.encode(identity.public_key())}});
        let mut input = b"ornova/register/v0\0".to_vec();
        input.extend([0x11; 16]);
        for s in [origin, account.as_str()] {
            input.extend((s.len() as u16).to_be_bytes());
            input.extend(s.as_bytes());
        }
        input.extend([0x33; 16]);
        input.extend([4; 32]);
        input.extend(1050u64.to_be_bytes());
        input.extend(hex_bytes::<32>(&identity.device_id()).unwrap());
        input.extend(identity.public_key());
        v["signing_input"] = json!(URL_SAFE_NO_PAD.encode(input));
        v
    }
    #[test]
    fn registration_signs_only_locally_reconstructed_challenge() {
        use ed25519_dalek::{Signature, Verifier, VerifyingKey};
        let id = Identity::generate().unwrap();
        let v = challenge(&id);
        let sign = |v: &Value| {
            proof(
                &id,
                v,
                "https://localhost",
                &"11".repeat(16),
                &"22".repeat(16),
                1000,
            )
        };
        let signature = Signature::from_bytes(&decode::<64>(&sign(&v).unwrap()).unwrap());
        VerifyingKey::from_bytes(&id.public_key())
            .unwrap()
            .verify(
                &URL_SAFE_NO_PAD
                    .decode(v["signing_input"].as_str().unwrap())
                    .unwrap(),
                &signature,
            )
            .unwrap();
        for field in [
            "normalized_https_origin",
            "server_instance_id",
            "account_subject",
            "device_id",
            "signing_input",
            "nonce",
        ] {
            let mut bad = v.clone();
            bad[field] = json!("different");
            assert!(sign(&bad).is_err(), "{field}");
        }
        for expiry in [1000, 1061] {
            let mut bad = v.clone();
            bad["expires_at"] = json!(expiry);
            assert!(sign(&bad).is_err());
        }
        let mut bad = v.clone();
        bad["identity_key"]["public_key"] = json!(URL_SAFE_NO_PAD.encode([0; 32]));
        assert!(sign(&bad).is_err());
    }
}
