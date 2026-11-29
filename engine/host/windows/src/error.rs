// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;

pub(crate) fn fail(code: MediaErrorCode, stage: MediaStage, detail: &str) -> MediaError {
    MediaError {
        code,
        stage,
        detail: detail.chars().take(512).collect(),
        retryable: !matches!(
            code,
            MediaErrorCode::Unsupported | MediaErrorCode::InvalidInput
        ),
        upstream_code: None,
    }
}
pub(crate) fn io(stage: MediaStage, action: &str, error: std::io::Error) -> MediaError {
    let mut value = fail(MediaErrorCode::Io, stage, action);
    value.upstream_code = error.raw_os_error();
    value
}
pub(crate) fn cancelled() -> MediaError {
    fail(
        MediaErrorCode::Cancelled,
        MediaStage::Stop,
        "被控会话已取消",
    )
}
