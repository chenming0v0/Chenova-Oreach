// SPDX-License-Identifier: AGPL-3.0-only
mod authorization;
mod bitrate;
mod cancellation;
mod control;
mod control_reader;
mod dependencies;
mod events;
mod operations;
mod pairing;
mod requests;
mod retirement;
mod state;
mod stream_ack_evidence;
mod stream_change;
mod stream_client;
mod stream_events;
mod stream_features;
mod stream_host;
mod stream_job;
mod stream_receipts;
mod stream_state;
mod stream_wire;
mod worker;

pub use authorization::{ApprovedMedia, ManualMediaInvitation, MediaRouteAcceptor, RouteTransport};
pub use dependencies::{
    HostHooks, MediaAdapters, PlatformAccess, PlatformHold, StreamRouteEvent, StreamRouteValidation,
};
use oreach_media_api::*;
pub use state::MediaManager;

pub(crate) fn failure(code: MediaErrorCode, stage: MediaStage, detail: &str) -> MediaError {
    MediaError {
        code,
        stage,
        detail: detail.chars().take(512).collect(),
        retryable: matches!(
            code,
            MediaErrorCode::Busy
                | MediaErrorCode::Timeout
                | MediaErrorCode::QueueFull
                | MediaErrorCode::Io
        ),
        upstream_code: None,
    }
}
pub fn request_error(error: MediaError) -> crate::Error {
    let code = serde_json::to_value(error.code)
        .expect("固定错误枚举可序列化")
        .as_str()
        .expect("错误码是字符串")
        .to_owned();
    // 直接构造，避免 Error::new 的512字节截断破坏完整 RequestFailure JSON。
    crate::Error {
        code,
        message: serde_json::to_string(&RequestFailure {
            schema_version: SchemaVersion,
            error,
        })
        .expect("媒体错误可序列化"),
    }
}
pub(crate) fn next_id() -> std::num::NonZeroU64 {
    use std::sync::atomic::{AtomicU64, Ordering};
    static NEXT: AtomicU64 = AtomicU64::new(1);
    let value = NEXT
        .try_update(Ordering::Relaxed, Ordering::Relaxed, |v| v.checked_add(1))
        .expect("进程媒体ID耗尽");
    std::num::NonZeroU64::new(value).expect("媒体ID非零")
}
