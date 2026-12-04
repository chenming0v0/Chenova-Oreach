// SPDX-License-Identifier: AGPL-3.0-only
use crate::{Engine, EngineError};
/// 平台启动时直接调用，参数来自随包配置和本机私有目录；这些入口不进入Engine::request。
impl Engine {
    pub fn configure_official_origin(&self, origin: &str) -> Result<(), EngineError> {
        self.inner
            .configure_official_origin(origin)
            .map_err(Into::into)
    }
    pub fn configure_tailscale(
        &self,
        library_path: std::path::PathBuf,
        state_dir: String,
        hostname: String,
        control_url: Option<String>,
    ) -> Result<(), EngineError> {
        self.inner
            .configure_tailscale(
                library_path,
                oreach_tunnel::Config {
                    state_dir,
                    hostname,
                    control_url,
                },
            )
            .map_err(Into::into)
    }
}
impl Engine {
    pub fn create_media_invitation(
        &self,
        bind: std::net::SocketAddr,
        advertise: Option<std::net::IpAddr>,
        expected_peer: [u8; 32],
        user_confirmed: bool,
    ) -> Result<oreach_core::media::ManualMediaInvitation, EngineError> {
        self.inner
            .create_media_invitation(bind, advertise, expected_peer, user_confirmed)
            .map_err(Into::into)
    }
    pub fn connect_media_invitation(
        &self,
        invite: &str,
        expected_peer: [u8; 32],
        user_confirmed: bool,
        cancel: oreach_core::media::MediaConnectCancel,
        timeout: std::time::Duration,
    ) -> Result<oreach_core::media::ApprovedMedia, EngineError> {
        self.inner
            .connect_media_invitation(invite, expected_peer, user_confirmed, cancel, timeout)
            .map_err(Into::into)
    }
}

impl Engine {
    /// 平台assembly保留管理器所有者，安装真实backend/route并等待回收。
    pub fn media_manager(&self) -> oreach_core::media::MediaManager {
        self.media.clone()
    }
    pub fn take_media_transport(
        &self,
        route_id: &str,
    ) -> Result<oreach_core::media::RouteTransport, EngineError> {
        self.inner
            .take_media_transport(route_id)
            .map_err(Into::into)
    }
    pub fn take_tailnet_media(
        &self,
        route_id: &str,
    ) -> Result<oreach_core::tailnet_media::TailnetMediaOwner, EngineError> {
        self.inner.take_tailnet_media(route_id).map_err(Into::into)
    }
    pub fn authenticated_session(
        &self,
    ) -> Result<oreach_core::control_plane::AuthenticatedSessionRef, EngineError> {
        self.inner.authenticated_session().map_err(Into::into)
    }
    pub fn tailscale_peer(
        &self,
        peer_id: &str,
    ) -> Result<oreach_core::TailnetPeerRef, EngineError> {
        self.inner.tailscale_peer(peer_id).map_err(Into::into)
    }
}
