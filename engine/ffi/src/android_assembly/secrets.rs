// SPDX-License-Identifier: AGPL-3.0-only
use super::failure;
use crate::assembly::PlatformMediaSecrets;
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_media_api::*;
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

pub(super) struct Secrets {
    callback: Box<dyn PlatformMediaSecrets>,
    profile: Mutex<Option<String>>,
}
impl Secrets {
    pub fn new(callback: Box<dyn PlatformMediaSecrets>) -> Arc<Self> {
        Arc::new(Self {
            callback,
            profile: Mutex::new(None),
        })
    }
    pub fn bind(&self, profile: Option<&str>) {
        *self.profile.lock().unwrap() = profile.map(|p| URL_SAFE_NO_PAD.encode(p.as_bytes()));
    }
    pub fn bind_tailnet(&self, namespace: String) {
        *self.profile.lock().unwrap() = Some(namespace);
    }
    fn key(&self, key: &str) -> MediaResult<String> {
        let profile = self
            .profile
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| failure(MediaErrorCode::Unauthorized, "没有当前配对profile"))?;
        if !key.starts_with("gamestream/v1/") {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                "配对密钥命名空间无效",
            ));
        }
        if profile.starts_with("tailnet/") {
            Ok(format!("{profile}/{key}"))
        } else {
            Ok(format!("profile/{profile}/{key}"))
        }
    }
}
impl PairingSecretStore for Secrets {
    fn read(&self, key: &str) -> MediaResult<Option<Zeroizing<Vec<u8>>>> {
        self.callback
            .read(self.key(key)?)
            .map(|v| v.map(Zeroizing::new))
            .map_err(|_| failure(MediaErrorCode::Io, "Keystore配对读取失败"))
    }
    fn write(&self, key: &str, value: &[u8]) -> MediaResult<()> {
        self.callback
            .write(self.key(key)?, value.to_vec())
            .map_err(|_| failure(MediaErrorCode::Io, "Keystore配对写入失败"))
    }
    fn remove(&self, key: &str) -> MediaResult<()> {
        self.callback
            .remove(self.key(key)?)
            .map_err(|_| failure(MediaErrorCode::Io, "Keystore配对删除失败"))
    }
}
