// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::error,
    runtime::{lock, Stop, POLL},
};
use oreach_media_api::{
    MediaChannel, MediaErrorCode as Code, MediaResult, RouteKind, SessionLease,
    StreamControlProfile, StreamRevision, STREAM_DATAGRAM_HEADER_BYTES,
};
use std::{
    collections::VecDeque,
    sync::{
        atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering},
        Arc, Condvar, Mutex,
    },
    time::{Duration, Instant},
};

/// 管理器提供已协商或实际捕获的上界；包含上游加密/RTP/ENet开销。
#[derive(Clone, Copy, Debug)]
pub struct DatagramRequirements {
    pub video_overhead: usize,
    pub max_audio_payload: usize,
    pub max_control_payload: usize,
    pub requested_video_packet_size: u32,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct MtuPlan {
    pub max_datagram_size: usize,
    pub max_udp_payload: usize,
    pub video_packet_size: u32,
}
impl DatagramRequirements {
    /// QUIC从1200起步；等待真实探测值，期间持续检查授权且不消费任何读者。
    pub(crate) fn negotiate_quic(
        self,
        session: &ornova::MediaSession,
        lease: &SessionLease,
        profile: StreamControlProfile,
    ) -> MediaResult<MtuPlan> {
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            lease.validate()?;
            let size = session
                .max_datagram_size()
                .map_err(crate::error::ornova_error)?;
            match self.negotiate_for(size, profile) {
                Ok(plan) => return Ok(plan),
                Err(err) if err.code == Code::MtuUnsupported && Instant::now() < deadline => {
                    std::thread::sleep(Duration::from_millis(20));
                }
                Err(err) => return Err(err),
            }
        }
    }
    pub fn negotiate(self, max_datagram_size: usize) -> MediaResult<MtuPlan> {
        self.negotiate_for(max_datagram_size, StreamControlProfile::Legacy)
    }
    pub fn negotiate_for(
        self,
        max_datagram_size: usize,
        profile: StreamControlProfile,
    ) -> MediaResult<MtuPlan> {
        let envelope = envelope_bytes(profile);
        let payload = max_datagram_size.saturating_sub(envelope);
        if !(256..=1024).contains(&self.requested_video_packet_size)
            || !self.requested_video_packet_size.is_multiple_of(16)
        {
            return Err(error(
                Code::InvalidInput,
                "video packet_size 必须为256..1024的16字节倍数",
            ));
        }
        for (channel, len) in [
            ("audio", self.max_audio_payload),
            ("control", self.max_control_payload),
        ] {
            if len > payload {
                return Err(error(
                    Code::MtuUnsupported,
                    format!("{channel} UDP上界={len}，封套={envelope}，DATAGRAM上限={max_datagram_size}"),
                ));
            }
        }
        let video = (payload.saturating_sub(self.video_overhead) / 16 * 16)
            .min(self.requested_video_packet_size as usize);
        if profile == StreamControlProfile::StreamV2
            && video < self.requested_video_packet_size as usize
        {
            return Err(error(Code::MtuUnsupported, format!(
                "固定 video packet_size={} overhead={} envelope={envelope} max_datagram={max_datagram_size}",
                self.requested_video_packet_size, self.video_overhead,
            )));
        }
        if video < 256 {
            return Err(error(
                Code::MtuUnsupported,
                "DATAGRAM不能容纳最小视频包与实际开销",
            ));
        }
        Ok(MtuPlan {
            max_datagram_size,
            max_udp_payload: payload,
            video_packet_size: video as u32,
        })
    }
}
pub(crate) const fn envelope_bytes(profile: StreamControlProfile) -> usize {
    match profile {
        StreamControlProfile::Legacy => 10,
        StreamControlProfile::StreamV2 => STREAM_DATAGRAM_HEADER_BYTES,
    }
}
#[derive(Clone, Debug)]
pub struct RouteStatistics {
    pub kind: RouteKind,
    pub forwarded: [u64; 3],
    pub dropped: [u64; 3],
    pub oversize: [u64; 3],
    pub expired: [u64; 3],
    pub max_queue_age_us: [u64; 3],
    pub upstream_dropped_datagrams: u64,
}
#[derive(Default)]
pub(crate) struct Counters {
    pub forwarded: [AtomicU64; 3],
    pub dropped: [AtomicU64; 3],
    pub oversize: [AtomicU64; 3],
    pub expired: [AtomicU64; 3],
    pub age: [AtomicU64; 3],
}
impl Counters {
    pub fn snapshot(&self, kind: RouteKind, upstream: u64) -> RouteStatistics {
        let read = |v: &[AtomicU64; 3]| std::array::from_fn(|i| v[i].load(Ordering::Relaxed));
        RouteStatistics {
            kind,
            forwarded: read(&self.forwarded),
            dropped: read(&self.dropped),
            oversize: read(&self.oversize),
            expired: read(&self.expired),
            max_queue_age_us: read(&self.age),
            upstream_dropped_datagrams: upstream,
        }
    }
}
pub(crate) fn index(channel: MediaChannel) -> usize {
    (channel.wire_id() - 3) as usize
}
pub(crate) struct Packet {
    pub revision: StreamRevision,
    pub bytes: Vec<u8>,
    pub at: Instant,
}
pub(crate) struct PacketQueue {
    revision: StreamRevision,
    packets: Mutex<VecDeque<Packet>>,
    closed: AtomicBool,
    ready: Condvar,
    cap: AtomicUsize,
    video: Option<Arc<crate::video_queue::VideoDirection>>,
    age: Duration,
    index: usize,
}
impl PacketQueue {
    pub fn for_revision(channel: MediaChannel, revision: StreamRevision) -> Self {
        let (cap, age) = match channel {
            MediaChannel::Video => (64, crate::video_queue::VIDEO_AGE_MS),
            MediaChannel::Control => (32, 100),
            _ => (32, 50),
        };
        Self {
            revision,
            packets: Mutex::new(VecDeque::new()),
            closed: AtomicBool::new(false),
            ready: Condvar::new(),
            cap: AtomicUsize::new(cap),
            video: None,
            age: Duration::from_millis(age),
            index: index(channel),
        }
    }
    pub fn with_tailnet_video(
        mut self,
        cap: usize,
        video: Arc<crate::video_queue::VideoDirection>,
    ) -> Self {
        self.video = Some(video);
        self.set_capacity(cap);
        self
    }
    pub fn set_capacity(&self, cap: usize) {
        self.cap.store(cap, Ordering::Relaxed);
    }
    pub fn forwarded(&self, counters: &Counters) {
        counters.forwarded[self.index].fetch_add(1, Ordering::Relaxed);
        if let Some(video) = &self.video {
            video.forwarded.fetch_add(1, Ordering::Relaxed);
        }
    }
    pub fn delivery_dropped(&self, counters: &Counters) {
        counters.dropped[self.index].fetch_add(1, Ordering::Relaxed);
        if let Some(video) = &self.video {
            video.delivery_dropped.fetch_add(1, Ordering::Relaxed);
        }
    }
    fn expired(&self, packet: &Packet, counters: &Counters) -> bool {
        let age = packet.at.elapsed();
        counters.age[self.index].fetch_max(age.as_micros() as u64, Ordering::Relaxed);
        if age >= self.age {
            if let Some(video) = &self.video {
                video.expired.fetch_add(1, Ordering::Relaxed);
            }
            counters.expired[self.index].fetch_add(1, Ordering::Relaxed);
            counters.dropped[self.index].fetch_add(1, Ordering::Relaxed);
            true
        } else {
            false
        }
    }
    pub fn push(&self, bytes: Vec<u8>, counters: &Counters) {
        let mut packets = lock(&self.packets);
        if self.closed.load(Ordering::Acquire) {
            return;
        }
        while packets.front().is_some_and(|p| p.at.elapsed() >= self.age) {
            if let Some(packet) = packets.pop_front() {
                self.expired(&packet, counters);
            }
        }
        // 码率下调后，在下一次入队时一起释放超过新容量的旧包。
        let discard = (packets.len() + 1).saturating_sub(self.cap.load(Ordering::Relaxed));
        if discard != 0 {
            packets.drain(..discard);
            counters.dropped[self.index].fetch_add(discard as u64, Ordering::Relaxed);
        }
        if let Some(video) = &self.video {
            video.received.fetch_add(1, Ordering::Relaxed);
            if discard != 0 {
                video.full.fetch_add(discard as u64, Ordering::Relaxed);
            }
        }
        packets.push_back(Packet {
            revision: self.revision,
            bytes,
            at: Instant::now(),
        });
        self.ready.notify_one();
    }
    pub fn pop(&self, stop: &Stop, counters: &Counters) -> Option<Packet> {
        let mut packets = lock(&self.packets);
        loop {
            if stop.is_set() {
                packets.clear();
                return None;
            }
            if let Some(packet) = packets.pop_front() {
                if !self.expired(&packet, counters) {
                    return Some(packet);
                }
            } else {
                packets = self
                    .ready
                    .wait_timeout(packets, POLL)
                    .unwrap_or_else(|p| p.into_inner())
                    .0;
            }
        }
    }
    pub fn still_fresh(&self, packet: &Packet, counters: &Counters) -> bool {
        !self.expired(packet, counters)
    }
    pub fn clear(&self) {
        let mut packets = lock(&self.packets);
        self.closed.store(true, Ordering::Release);
        packets.clear();
        self.ready.notify_all();
    }
}

#[cfg(test)]
#[path = "../../../tests/media/transport/tailnet_video_queue.rs"]
mod tailnet_video_queue;
