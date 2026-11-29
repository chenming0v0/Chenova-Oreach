// SPDX-License-Identifier: AGPL-3.0-only
use std::sync::Arc;

uniffi::setup_scaffolding!("oreach_engine");

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum EngineError {
    #[error("{code}: {message}")]
    Failure { code: String, message: String },
}

impl From<oreach_core::Error> for EngineError {
    fn from(error: oreach_core::Error) -> Self {
        Self::Failure {
            code: error.code,
            message: error.message,
        }
    }
}

#[derive(uniffi::Object)]
pub struct Engine {
    inner: oreach_core::Engine,
}

#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn new(identity_pkcs8: Option<String>) -> Result<Arc<Self>, EngineError> {
        Ok(Arc::new(Self {
            inner: oreach_core::Engine::new(identity_pkcs8)?,
        }))
    }

    pub fn request(&self, operation: String, payload: String) -> Result<String, EngineError> {
        self.inner.request(&operation, &payload).map_err(Into::into)
    }

    pub fn shutdown(&self) {
        self.inner.shutdown();
    }
}
