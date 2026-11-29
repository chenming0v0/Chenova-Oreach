// SPDX-License-Identifier: AGPL-3.0-only
use super::error;
use crate::{
    assembly::{MediaAuthorizationView, PlatformMediaRole, PlatformMediaSecrets},
    Engine, EngineError,
};
use oreach_media_api::MediaErrorCode as Code;
use std::sync::Arc;

/// 描述仅用于匹配当前Engine可信批准，不可创建或升级授权。
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct AndroidMediaRouteBinding {
    pub profile_id: String,
    pub route_id: String,
    pub session_id: String,
    pub peer_device_id: String,
    pub peer_public_key: String,
    pub role: PlatformMediaRole,
    pub generation: u64,
    pub grant: String,
}

#[uniffi::export]
impl Engine {
    /// 仅Application可信启动调用；库路径来自当前APK ClassLoader，不能来自网络DTO。
    pub fn configure_platform_android(
        &self,
        native_directory: String,
        private_directory: String,
        secrets: Box<dyn PlatformMediaSecrets>,
    ) -> Result<(), EngineError> {
        #[cfg(target_os = "android")]
        {
            let mut slot = self.android_assembly.lock().unwrap();
            if slot.is_some() {
                return Err(error(Code::Busy, "Android媒体组件已经配置"));
            }
            *slot = Some(super::AndroidAssembly::new(
                self.media.clone(),
                self.platform.clone(),
                native_directory,
                private_directory,
                secrets,
            )?);
            Ok(())
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (native_directory, private_directory, secrets);
            Err(error(Code::Unsupported, "当前平台不是Android"))
        }
    }
    pub fn android_media_take_route(
        self: Arc<Self>,
        binding: AndroidMediaRouteBinding,
    ) -> Result<u64, EngineError> {
        #[cfg(target_os = "android")]
        {
            self.android_media_assembly()?.begin(&self, binding)
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = binding;
            Err(error(Code::Unsupported, "当前平台不是Android"))
        }
    }
    pub fn android_media_status(
        &self,
        authorization_id: u64,
    ) -> Result<MediaAuthorizationView, EngineError> {
        #[cfg(target_os = "android")]
        {
            Ok(self
                .android_media_assembly()?
                .current(authorization_id)?
                .view
                .lock()
                .unwrap()
                .clone())
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台不是Android"))
        }
    }
    pub fn android_media_start(
        &self,
        authorization_id: u64,
        options: String,
        surface_id: Option<u64>,
    ) -> Result<String, EngineError> {
        #[cfg(target_os = "android")]
        {
            self.android_media_assembly()?
                .start(self, authorization_id, options, surface_id)
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (authorization_id, options, surface_id);
            Err(error(Code::Unsupported, "当前平台不是Android"))
        }
    }
    pub fn android_media_interrupt(&self, authorization_id: u64) -> Result<(), EngineError> {
        #[cfg(target_os = "android")]
        {
            self.android_media_assembly()?.interrupt(authorization_id)
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台不是Android"))
        }
    }
    pub fn android_media_release(&self, authorization_id: u64) -> Result<(), EngineError> {
        #[cfg(target_os = "android")]
        {
            self.android_media_assembly()?.release(authorization_id)
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台不是Android"))
        }
    }
    /// 不接受壳JSON作为授权；逐次检查活引用或Tailnet owner、lease、token及后端登记的media上下文。
    pub fn android_media_is_authorized(
        &self,
        authorization_id: u64,
        media_id: u64,
        generation: u64,
        platform_token: u64,
    ) -> bool {
        #[cfg(target_os = "android")]
        {
            self.android_media_assembly()
                .and_then(|a| {
                    a.authorized(self, authorization_id, media_id, generation, platform_token)
                })
                .is_ok()
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (authorization_id, media_id, generation, platform_token);
            false
        }
    }
}
#[cfg(target_os = "android")]
impl Engine {
    fn android_media_assembly(&self) -> Result<Arc<super::AndroidAssembly>, EngineError> {
        self.android_assembly
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| error(Code::Unsupported, "Android媒体组件尚未配置"))
    }
}
