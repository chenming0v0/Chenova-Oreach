// SPDX-License-Identifier: AGPL-3.0-only
//! 媒体授权、资源和操作均独立于诊断连接。
#[path = "media_manager/mod.rs"]
mod manager;
pub(crate) use crate::media_connection::TransportSlot;
pub use manager::*;
// 未装配平台适配器时，info能力保持false。
pub const HOST_SUPPORTED: bool = false;
pub const CLIENT_SUPPORTED: bool = false;

pub use ornova::CancelHandle as MediaConnectCancel;
impl crate::Engine {
    /// 平台专用入口，复用本Engine身份；媒体批准与诊断权限分开。
    pub fn create_media_invitation(
        &self,
        bind: std::net::SocketAddr,
        advertise: Option<std::net::IpAddr>,
        expected_peer: [u8; 32],
        user_confirmed: bool,
    ) -> oreach_media_api::MediaResult<ManualMediaInvitation> {
        use std::sync::atomic::Ordering;
        if self.closed.load(Ordering::Acquire) {
            return Err(manager::failure(
                oreach_media_api::MediaErrorCode::InvalidState,
                oreach_media_api::MediaStage::Authorization,
                "引擎已关闭",
            ));
        }
        let identity = oreach_mini_backend::copy_identity(&self.identity).map_err(|_| {
            manager::failure(
                oreach_media_api::MediaErrorCode::Io,
                oreach_media_api::MediaStage::Authorization,
                "本机身份不可用",
            )
        })?;
        ManualMediaInvitation::create(identity, bind, advertise, expected_peer, user_confirmed)
    }
    /// 后台线程调用；cancel由本机平台保留，连接等待中也可立即取消。
    pub fn connect_media_invitation(
        &self,
        invite: &str,
        expected_peer: [u8; 32],
        user_confirmed: bool,
        cancel: MediaConnectCancel,
        timeout: std::time::Duration,
    ) -> oreach_media_api::MediaResult<ApprovedMedia> {
        use std::sync::atomic::Ordering;
        if self.closed.load(Ordering::Acquire) {
            return Err(manager::failure(
                oreach_media_api::MediaErrorCode::InvalidState,
                oreach_media_api::MediaStage::Authorization,
                "引擎已关闭",
            ));
        }
        let identity = oreach_mini_backend::copy_identity(&self.identity).map_err(|_| {
            manager::failure(
                oreach_media_api::MediaErrorCode::Io,
                oreach_media_api::MediaStage::Authorization,
                "本机身份不可用",
            )
        })?;
        ManualMediaInvitation::connect(
            identity,
            invite,
            expected_peer,
            user_confirmed,
            cancel,
            timeout,
        )
    }
}

impl crate::Engine {
    /// 平台壳与core共享同一管理器实例。
    pub fn attach_media(&self, manager: MediaManager) -> crate::Result<()> {
        let mut slot = self.media_manager.lock().map_err(|_| crate::Error::io())?;
        if self.closed.load(std::sync::atomic::Ordering::Acquire) || slot.is_some() {
            return Err(crate::Error::new("busy", "媒体管理器已装配或引擎已关闭"));
        }
        *slot = Some(manager);
        Ok(())
    }
    pub(crate) fn media_request(&self, operation: &str, payload: &str) -> crate::Result<String> {
        let manager = self
            .media_manager
            .lock()
            .map_err(|_| crate::Error::io())?
            .clone()
            .ok_or_else(|| {
                request_error(manager::failure(
                    oreach_media_api::MediaErrorCode::Unsupported,
                    oreach_media_api::MediaStage::Request,
                    "平台尚未装配媒体管理器",
                ))
            })?;
        manager.request(operation, payload).map_err(request_error)
    }
    pub(crate) fn media_ready(&self, host: bool) -> bool {
        let manager = self
            .media_manager
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        manager.map_or(
            if host {
                HOST_SUPPORTED
            } else {
                CLIENT_SUPPORTED
            },
            |manager| {
                let caps = manager.capabilities();
                if host {
                    caps.host.compiled && caps.host.available
                } else {
                    caps.client.compiled && caps.client.available
                }
            },
        )
    }
    pub(crate) fn stop_media(&self) -> crate::Result<()> {
        let manager = self
            .media_manager
            .lock()
            .map_err(|_| crate::Error::io())?
            .clone();
        if let Some(manager) = manager {
            manager.shutdown().map_err(request_error)?;
        }
        Ok(())
    }
}
