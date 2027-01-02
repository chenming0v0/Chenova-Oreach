// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use crate::{
    video_queue::{startup_capacity, video_capacity},
    TailnetVideoCounters,
};
use std::num::NonZeroU64;

#[test]
fn burst_resize_and_directional_diagnostics() {
    let video = TailnetVideoCounters::default();
    let counters = Counters::default();
    let mut queue = PacketQueue::for_revision(MediaChannel::Video, NonZeroU64::MIN)
        .with_tailnet_video(startup_capacity(1024), video.outgoing.clone());
    assert_eq!(queue.age, Duration::from_millis(50));
    assert_eq!(startup_capacity(1024), 3052);
    assert_eq!(video_capacity(100_000, 1024), 2076);
    assert_eq!(video_capacity(500_000, 256), 4096);
    assert_eq!(video_capacity(2_000, 1024), 64);
    assert_eq!(video_capacity(8_000, 1024), 167);
    // 手工推进单包的年龄，让队列满与过期两个断言独立于测试机器调度。
    queue.age = Duration::from_secs(3600);
    queue.set_capacity(video_capacity(100_000, 1024));
    for i in 0..512u16 {
        let mut fragment = vec![0; 1024];
        fragment[..2].copy_from_slice(&i.to_be_bytes());
        queue.push(fragment, &counters);
    }
    assert_eq!(video.diagnostics()["video_tx_full"], 0);
    let stop = Stop::default();
    assert_eq!(queue.pop(&stop, &counters).unwrap().bytes[..2], [0, 0]);
    queue.forwarded(&counters);
    queue.set_capacity(video_capacity(2_000, 1024));
    queue.push(vec![1], &counters);
    let mut next = queue.pop(&stop, &counters).unwrap();
    assert_eq!(next.bytes[..2], 449u16.to_be_bytes());
    queue.age = Duration::from_millis(50);
    next.at -= queue.age;
    assert!(!queue.still_fresh(&next, &counters));
    let incoming = PacketQueue::for_revision(MediaChannel::Video, NonZeroU64::MIN)
        .with_tailnet_video(64, video.incoming.clone());
    incoming.push(vec![9], &counters);
    incoming.pop(&stop, &counters).unwrap();
    incoming.delivery_dropped(&counters);
    assert_eq!(
        video.diagnostics(),
        serde_json::json!({
            "video_local_rx": 513, "video_ts_tx": 1, "video_tx_full": 448,
            "video_tx_expired": 1, "video_tx_send_dropped": 0,
            "video_ts_rx": 1, "video_local_tx": 0, "video_rx_full": 0,
            "video_rx_expired": 0, "video_rx_send_dropped": 1,
            "video_ts_receive_buffer_bytes": 0, "video_ts_receive_dropped": 0,
        })
    );
    assert_eq!(counters.dropped[0].load(Ordering::Relaxed), 450);
}
