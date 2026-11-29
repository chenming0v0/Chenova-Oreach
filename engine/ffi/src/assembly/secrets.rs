// SPDX-License-Identifier: AGPL-3.0-only
use crate::EngineError;
#[uniffi::export(callback_interface)]
pub trait PlatformMediaSecrets: Send + Sync {
    fn read(&self, key: String) -> Result<Option<Vec<u8>>, EngineError>;
    fn write(&self, key: String, value: Vec<u8>) -> Result<(), EngineError>;
    fn remove(&self, key: String) -> Result<(), EngineError>;
}
impl From<uniffi::UnexpectedUniFFICallbackError> for EngineError {
    fn from(_: uniffi::UnexpectedUniFFICallbackError) -> Self {
        Self::Failure {
            code: "io".into(),
            detail: "配对安全存储回调异常".into(),
        }
    }
}
#[cfg(windows)]
pub(super) struct Store(pub Box<dyn PlatformMediaSecrets>);
#[cfg(windows)]
fn failure() -> oreach_media_api::MediaError {
    oreach_media_api::MediaError {
        code: oreach_media_api::MediaErrorCode::Io,
        stage: oreach_media_api::MediaStage::Pairing,
        detail: "配对安全存储不可用".into(),
        retryable: true,
        upstream_code: None,
    }
}
#[cfg(windows)]
impl oreach_media_api::PairingSecretStore for Store {
    fn read(
        &self,
        key: &str,
    ) -> oreach_media_api::MediaResult<Option<zeroize::Zeroizing<Vec<u8>>>> {
        self.0
            .read(key.into())
            .map(|v| v.map(zeroize::Zeroizing::new))
            .map_err(|_| failure())
    }
    fn write(&self, key: &str, value: &[u8]) -> oreach_media_api::MediaResult<()> {
        self.0
            .write(key.into(), value.to_vec())
            .map_err(|_| failure())
    }
    fn remove(&self, key: &str) -> oreach_media_api::MediaResult<()> {
        self.0.remove(key.into()).map_err(|_| failure())
    }
}
