// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::{MediaError, MediaErrorCode as Code, MediaStage};
use std::io;

pub(crate) fn error(code: Code, detail: impl Into<String>) -> MediaError {
    MediaError {
        code,
        stage: MediaStage::Route,
        detail: detail.into(),
        retryable: matches!(code, Code::PortInUse | Code::Busy | Code::Timeout),
        upstream_code: None,
    }
}
pub(crate) fn io_error(value: io::Error) -> MediaError {
    error(
        match value.kind() {
            io::ErrorKind::AddrInUse => Code::PortInUse,
            io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => Code::Timeout,
            _ => Code::Io,
        },
        "本地媒体 socket 操作失败",
    )
}
pub(crate) fn ornova_error(value: ornova::Error) -> MediaError {
    error(
        match value {
            ornova::Error::Timeout => Code::Timeout,
            ornova::Error::Cancelled => Code::Cancelled,
            ornova::Error::AuthorizationDenied => Code::Unauthorized,
            ornova::Error::DatagramTooLarge => Code::MtuUnsupported,
            ornova::Error::Unavailable => Code::QueueFull,
            ornova::Error::InvalidState => Code::InvalidState,
            _ => Code::TransportClosed,
        },
        "Ornova 媒体操作失败",
    )
}
pub(crate) fn tunnel_error(value: oreach_tunnel::Error) -> MediaError {
    error(
        match value.code.as_str() {
            "timeout" | "deadline_exceeded" => Code::Timeout,
            "canceled" | "cancelled" => Code::Cancelled,
            "address_in_use" | "port_in_use" => Code::PortInUse,
            "packet_too_large" | "buffer_too_small" => Code::MtuUnsupported,
            "io" => Code::Io,
            "unsupported" => Code::Unsupported,
            "busy" | "resource_limit" => Code::Busy,
            "not_logged_in" | "peer_unavailable" => Code::Unauthorized,
            _ => Code::TransportClosed,
        },
        "tsnet 用户态 socket 操作失败",
    )
}
pub(crate) fn would_block(value: &io::Error) -> bool {
    matches!(
        value.kind(),
        io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock | io::ErrorKind::Interrupted
    )
}
