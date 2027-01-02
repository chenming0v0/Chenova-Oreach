// SPDX-License-Identifier: AGPL-3.0-only
pub mod android_assembly;
pub mod assembly;
#[cfg(any(windows, target_os = "android"))]
mod media_stream;
pub mod platform;
mod trusted;
use oreach_core::media::{ApprovedMedia, MediaAdapters, MediaManager, RouteTransport};
use oreach_media_api::MediaError;
use std::sync::Arc;
use zeroize::Zeroizing;

uniffi::setup_scaffolding!("oreach_engine");
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum EngineError {
    #[error("{code}: {detail}")]
    Failure { code: String, detail: String },
}
impl From<oreach_core::Error> for EngineError {
    fn from(error: oreach_core::Error) -> Self {
        Self::Failure {
            code: error.code,
            detail: error.message,
        }
    }
}
impl From<MediaError> for EngineError {
    fn from(error: MediaError) -> Self {
        oreach_core::media::request_error(error).into()
    }
}
#[derive(uniffi::Object)]
pub struct Engine {
    inner: oreach_core::Engine,
    media: MediaManager,
    platform: Arc<platform::PlatformRegistry>,
    #[cfg(target_os = "android")]
    android_assembly: std::sync::Mutex<Option<Arc<android_assembly::AndroidAssembly>>>,
    #[cfg(windows)]
    assembly: std::sync::Mutex<Option<Arc<assembly::WindowsAssembly>>>,
}
#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn new(identity_pkcs8: Option<String>) -> Result<Arc<Self>, EngineError> {
        let inner = oreach_core::Engine::new(identity_pkcs8)?;
        let platform = platform::PlatformRegistry::new()?;
        let media = MediaManager::new(platform.clone());
        inner.attach_media(media.clone())?;
        platform.attach(media.clone());
        Ok(Arc::new(Self {
            inner,
            media,
            platform,
            #[cfg(target_os = "android")]
            android_assembly: std::sync::Mutex::new(None),
            #[cfg(windows)]
            assembly: std::sync::Mutex::new(None),
        }))
    }
    /// 仅由本机平台启动配置调用；不接受网络消息提供的来源或库路径。
    pub fn configure_platform_official(&self, origin: String) -> Result<(), EngineError> {
        self.configure_official_origin(&origin)
    }
    pub fn configure_platform_tailscale(
        &self,
        library_path: String,
        state_dir: String,
        hostname: String,
        control_url: Option<String>,
    ) -> Result<(), EngineError> {
        self.configure_tailscale(
            std::path::PathBuf::from(library_path),
            state_dir,
            hostname,
            control_url,
        )
    }
    pub fn media_offer(&self) -> Result<String, EngineError> {
        serde_json::to_string(&self.media.received_offer()?).map_err(|_| EngineError::Failure {
            code: "internal".into(),
            detail: "媒体offer序列化失败".into(),
        })
    }
    pub fn platform_token(&self) -> u64 {
        self.platform.token()
    }
    pub fn request(&self, operation: String, payload: String) -> Result<String, EngineError> {
        let payload = Zeroizing::new(payload);
        if operation.starts_with("media.") {
            self.media.request(&operation, &payload).map_err(Into::into)
        } else {
            self.inner.request(&operation, &payload).map_err(Into::into)
        }
    }
    /// 平台壳应调用可报告busy的入口，成功后才能销毁壳HWND或关闭引擎句柄。
    pub fn shutdown_media(&self) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            let assembly = self.assembly.lock().unwrap().clone();
            if let Some(assembly) = assembly {
                assembly.close()?;
            }
        }
        #[cfg(target_os = "android")]
        {
            let assembly = self.android_assembly.lock().unwrap().clone();
            if let Some(assembly) = assembly {
                assembly.close()?;
            }
        }
        self.platform.begin_close();
        self.media.shutdown()?;
        self.platform.finish_close()?;
        self.inner.try_shutdown()?;
        Ok(())
    }
    pub fn shutdown(&self) {
        let _ = self.shutdown_media();
    }
}
impl Engine {
    /// 可信本机装配；不导出通用JSON或网络登记适配器入口。
    pub fn configure_media(&self, adapters: MediaAdapters) -> Result<(), EngineError> {
        self.media.configure(adapters).map_err(Into::into)
    }
    pub fn authorize_media(&self, approved: ApprovedMedia) -> Result<RouteTransport, EngineError> {
        self.media.authorize(approved).map_err(Into::into)
    }
    pub fn media_pairing_control(&self) -> Arc<dyn oreach_media_api::PairingControl> {
        self.media.pairing_control()
    }
}
impl Drop for Engine {
    fn drop(&mut self) {
        let _ = self.shutdown_media();
    }
}
