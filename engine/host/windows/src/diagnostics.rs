// SPDX-License-Identifier: AGPL-3.0-only
use crate::output_summary::classify;
use crate::worker::Session;
use oreach_media_api::{session_log, MediaError};
use serde_json::json;

pub(crate) fn failure(source: &str, error: &MediaError, session: &Session) {
    snapshot(source, session);
    session_log::record(
        "host",
        "host.failure",
        &format!(
            "source={source} media_id={} code={:?} stage={:?} upstream_code={:?}",
            session.request.context.media_id.0, error.code, error.stage, error.upstream_code
        ),
        true,
    );
}

pub(crate) fn snapshot(source: &str, session: &Session) {
    if !session_log::enabled() {
        return;
    }
    let seen = session.process.observation.lock().unwrap();
    let modes = seen.modes.diagnostics();
    let stream = seen.stream.diagnostics();
    let fields = json!({
        "source": source, "media_id": session.request.context.media_id,
        "generation": session.request.context.generation, "host_pid": session.process.child.pid,
        "active": seen.active, "disconnected": seen.disconnected,
        "capture_failed": seen.capture_failed, "runtime_capture_failed": seen.runtime_capture_failed,
        "port_failed": seen.port_failed, "mode_failure": modes["failure"], "probe_pending": modes["pending"],
        "stream_retired": stream["retired"], "stream_sequence": stream["sequence"],
        "session_serial": stream["session_serial"], "stream_revision": stream["stream_revision"],
    });
    session_log::record("host", "host.snapshot", &fields.to_string(), true);
}

/// 将宿主输出转换成固定分类和数值；不保存 PIN、请求、地址或凭据原文。
pub(crate) fn output(message: &str, stdout: bool) {
    if !session_log::enabled() {
        return;
    }
    if let Some(fields) = classify(message) {
        session_log::record(
            "host",
            "host.output",
            &format!("stdout={stdout} fields={fields}"),
            true,
        );
    }
}
