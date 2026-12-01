// SPDX-License-Identifier: AGPL-3.0-only
use crate::support::Events;
use oreach_media_api::RouteLease;
use oreach_media_transport::GameStreamProxy;
use serde_json::{json, Value};
use std::thread::JoinHandle;

// 收齐六通道结果后再断言，避免第一个panic遮住其余通道和队列统计。
pub fn join_channels(workers: Vec<JoinHandle<()>>) -> Vec<Value> {
    let channels = ["http", "https", "rtsp", "video", "control", "audio"];
    assert_eq!(workers.len(), channels.len());
    workers
        .into_iter()
        .zip(channels)
        .map(|(worker, channel)| match worker.join() {
            Ok(()) => json!({"channel": channel, "passed": true}),
            Err(error) => {
                let detail = error
                    .downcast_ref::<String>()
                    .map(String::as_str)
                    .or_else(|| error.downcast_ref::<&str>().copied())
                    .unwrap_or("工作线程返回了非字符串panic");
                json!({"channel": channel, "passed": false, "error": detail})
            }
        })
        .collect()
}

pub fn route_evidence(proxy: &GameStreamProxy, route: &RouteLease, events: &Events) -> Value {
    let statistics = match proxy.statistics(route) {
        Ok(value) => json!({
            "forwarded": value.forwarded,
            "dropped": value.dropped,
            "expired": value.expired,
            "oversize": value.oversize,
            "max_queue_age_us": value.max_queue_age_us,
            "upstream_dropped_datagrams": value.upstream_dropped_datagrams,
        }),
        Err(error) => json!({"error_code": error.code}),
    };
    let error_codes: Vec<_> = events
        .0
        .lock()
        .unwrap()
        .iter()
        .map(|error| error.code)
        .collect();
    json!({
        "valid": route.validate().is_ok(),
        "statistics": statistics,
        "error_codes": error_codes,
    })
}
