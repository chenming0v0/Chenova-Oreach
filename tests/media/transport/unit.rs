// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    limits::{Counters, PacketQueue},
    runtime::Stop,
    DatagramRequirements,
};
use oreach_media_api::*;
use std::{num::NonZeroU64, sync::atomic::Ordering, time::Duration};

#[test]
fn mtu_headers_and_queue_budgets_follow_frozen_contract() {
    assert_eq!(
        std::env::var("OREACH_MEDIA_CLOUD_ACK").as_deref(),
        Ok("hosted-runner")
    );
    let requirements = DatagramRequirements {
        requested_video_packet_size: 1024,
        video_overhead: 64,
        max_audio_payload: 512,
        max_control_payload: 1024,
    };
    assert_eq!(
        requirements.negotiate(1100).unwrap().video_packet_size,
        1024
    );
    assert_eq!(
        requirements.negotiate(1090).unwrap().video_packet_size,
        1008
    );
    assert_eq!(
        requirements.negotiate(1000).unwrap_err().code,
        MediaErrorCode::MtuUnsupported
    );
    let id = WireMediaId(NonZeroU64::new(9).unwrap());
    let packet = control::encode_datagram(id, MediaChannel::Video, &[0, 255, 0]);
    assert_eq!(&packet[..10], &[1, 3, 0, 0, 0, 0, 0, 0, 0, 9]);
    assert_eq!(control::decode_datagram(&packet).unwrap().2, &[0, 255, 0]);
    let context = MediaContext {
        media_id: MediaSessionId(NonZeroU64::new(3).unwrap()),
        wire_media_id: id,
        session_id: "session".into(),
        generation: Generation(NonZeroU64::new(2).unwrap()),
    };
    let mut header = control::tcp_header(&context, MediaChannel::Https).unwrap();
    header.extend([0, 1, 0]);
    let mut chunks = [header[..2].to_vec(), header[2..].to_vec()].into_iter();
    let (parsed, pending) = control::read_header(|| Ok(chunks.next())).unwrap();
    parsed.validate_for(&context).unwrap();
    assert_eq!(pending, [0, 1, 0]);
    assert!(control::read_header(|| Ok(Some(1025u32.to_be_bytes().to_vec()))).is_err());
    let counters = Counters::default();
    let queue = PacketQueue::for_revision(MediaChannel::Video, NonZeroU64::new(1).unwrap());
    for n in 0..65 {
        queue.push(vec![n], &counters);
    }
    assert_eq!(counters.dropped[0].load(Ordering::Relaxed), 1);
    let stop = Stop::default();
    assert_eq!(queue.pop(&stop, &counters).unwrap().bytes, [1]);
    std::thread::sleep(Duration::from_millis(60));
    queue.push(vec![99], &counters);
    assert_eq!(counters.expired[0].load(Ordering::Relaxed), 63);
    assert_eq!(queue.pop(&stop, &counters).unwrap().bytes, [99]);
    stop.cancel();
    assert!(queue.pop(&stop, &counters).is_none());
}

#[cfg(windows)]
#[test]
fn tailnet_host_video_socket_keeps_keyframe_burst_before_first_read() {
    use std::net::UdpSocket;

    let source = UdpSocket::bind("127.0.0.1:0").unwrap();
    let receiver = crate::ports::bind_host_udp(
        source.local_addr().unwrap(),
        MediaChannel::Video,
        RouteKind::Tailnet,
    )
    .unwrap();
    let target = receiver.local_addr().unwrap();
    // 1080p 关键帧连同纠错分片约 600 包，模拟收包线程在这一批发完后恢复调度。
    let mut packet = [0u8; 1040];
    for sequence in 0..600u16 {
        packet[..2].copy_from_slice(&sequence.to_be_bytes());
        assert_eq!(source.send_to(&packet, target).unwrap(), packet.len());
    }
    let mut received = Vec::new();
    for _ in 0..600 {
        assert_eq!(receiver.recv(&mut packet).unwrap(), packet.len());
        received.push(u16::from_be_bytes([packet[0], packet[1]]));
    }
    received.sort_unstable();
    assert!(received.into_iter().eq(0..600u16));
}
