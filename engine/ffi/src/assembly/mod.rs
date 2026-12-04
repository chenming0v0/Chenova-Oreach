// SPDX-License-Identifier: AGPL-3.0-only
mod api;
mod control_plane;
#[cfg(any(windows, target_os = "android", test))]
pub(crate) mod tailnet;
pub use control_plane::MediaRouteBinding;
#[cfg(windows)]
mod authorization;
#[cfg(windows)]
mod paths;
#[cfg(windows)]
mod route;
mod secrets;
#[cfg(windows)]
#[path = "../virtual_display/mod.rs"]
mod virtual_display;
#[cfg(windows)]
mod windows;
pub use api::{MediaAuthorizationPhase, MediaAuthorizationView, PlatformMediaRole};
pub use secrets::PlatformMediaSecrets;
#[cfg(windows)]
pub(crate) use windows::WindowsAssembly;

pub(crate) fn error(code: oreach_media_api::MediaErrorCode, detail: &str) -> crate::EngineError {
    oreach_media_api::MediaError {
        code,
        stage: oreach_media_api::MediaStage::Authorization,
        detail: detail.into(),
        retryable: matches!(
            code,
            oreach_media_api::MediaErrorCode::Busy | oreach_media_api::MediaErrorCode::Timeout
        ),
        upstream_code: None,
    }
    .into()
}
