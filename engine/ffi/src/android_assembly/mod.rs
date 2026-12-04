// SPDX-License-Identifier: AGPL-3.0-only
mod api;
pub use api::AndroidMediaRouteBinding;
#[cfg(target_os = "android")]
mod binding;
#[cfg(target_os = "android")]
mod host;
#[cfg(target_os = "android")]
mod job;
#[cfg(target_os = "android")]
mod lifecycle;
#[cfg(target_os = "android")]
mod route;
#[cfg(target_os = "android")]
mod runtime;
#[cfg(target_os = "android")]
mod secrets;
#[cfg(target_os = "android")]
pub(crate) use runtime::AndroidAssembly;

fn failure(code: oreach_media_api::MediaErrorCode, detail: &str) -> oreach_media_api::MediaError {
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
}
fn error(code: oreach_media_api::MediaErrorCode, detail: &str) -> crate::EngineError {
    failure(code, detail).into()
}
