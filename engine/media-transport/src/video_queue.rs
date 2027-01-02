// SPDX-License-Identifier: AGPL-3.0-only
use serde_json::{json, Value};
use std::sync::{
    atomic::{AtomicU64, Ordering::Relaxed},
    Arc,
};

pub(crate) const VIDEO_AGE_MS: u64 = 50;
const MAX_TOTAL_KBPS: u32 = 500_000;
// Adaptive protection is capped at 240% parity/data (keyframes), so queue
// capacity allows at most 3.4x the pure-video target.
const MAX_PARITY_PERCENT: u64 = 240;

/// Capacity for one 50ms window of video plus the agreed maximum FEC.
/// The encoder bitrate is not a total-network cap; FEC is additional traffic.
pub(crate) fn video_capacity(kbps: u32, packet_size: u32) -> usize {
    let total_kbps = (u64::from(kbps) * (100 + MAX_PARITY_PERCENT))
        .div_ceil(100)
        .min(u64::from(MAX_TOTAL_KBPS));
    let packets = (total_kbps * VIDEO_AGE_MS).div_ceil(8 * u64::from(packet_size));
    packets.clamp(64, 4096) as usize
}

pub(crate) fn startup_capacity(packet_size: u32) -> usize {
    // No encoder/FEC feedback exists at startup. Keep the existing bounded
    // product ceiling rather than interpreting the user's video target as total rate.
    let packets = (u64::from(MAX_TOTAL_KBPS) * VIDEO_AGE_MS)
        .div_ceil(8 * u64::from(packet_size));
    packets.clamp(64, 4096) as usize
}

#[derive(Default)]
pub(crate) struct VideoDirection {
    pub received: AtomicU64,
    pub forwarded: AtomicU64,
    pub delivery_dropped: AtomicU64,
    pub full: AtomicU64,
    pub expired: AtomicU64,
}

/// 一次 TS 媒体授权两条本地转发方向的有效视频包计数，关闭后仍可导出。
#[derive(Clone, Default)]
pub struct TailnetVideoCounters {
    pub(crate) outgoing: Arc<VideoDirection>,
    pub(crate) incoming: Arc<VideoDirection>,
    pub(crate) receive_buffer_bytes: Arc<AtomicU64>,
    pub(crate) receive_dropped: Arc<AtomicU64>,
}

impl TailnetVideoCounters {
    pub fn diagnostics(&self) -> Value {
        json!({
            "video_ts_receive_buffer_bytes": self.receive_buffer_bytes.load(Relaxed),
            "video_ts_receive_dropped": self.receive_dropped.load(Relaxed),
            "video_local_rx": self.outgoing.received.load(Relaxed),
            "video_ts_tx": self.outgoing.forwarded.load(Relaxed),
            "video_tx_send_dropped": self.outgoing.delivery_dropped.load(Relaxed),
            "video_tx_full": self.outgoing.full.load(Relaxed),
            "video_tx_expired": self.outgoing.expired.load(Relaxed),
            "video_ts_rx": self.incoming.received.load(Relaxed),
            "video_local_tx": self.incoming.forwarded.load(Relaxed),
            "video_rx_send_dropped": self.incoming.delivery_dropped.load(Relaxed),
            "video_rx_full": self.incoming.full.load(Relaxed),
            "video_rx_expired": self.incoming.expired.load(Relaxed),
        })
    }
}
