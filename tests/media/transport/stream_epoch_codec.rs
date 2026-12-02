// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    limits::{Counters, PacketQueue},
    runtime::Stop,
};
use oreach_media_api::*;
use std::num::NonZeroU64;

fn nz(value: u64) -> NonZeroU64 {
    NonZeroU64::new(value).unwrap()
}
fn context() -> MediaContext {
    MediaContext {
        media_id: MediaSessionId(nz(11)),
        wire_media_id: WireMediaId(nz(u64::MAX - 1)),
        session_id: "epoch-codec".into(),
        generation: Generation(nz(9)),
    }
}
#[test]
fn v1_and_v2_envelopes_keep_exact_layout_and_revision() {
    let id = context().wire_media_id;
    let bytes = [0, 1, 255, 0];
    let old = control::encode_packet(
        id,
        MediaChannel::Video,
        StreamControlProfile::Legacy,
        nz(1),
        &bytes,
    );
    assert_eq!(old.len(), 14);
    assert_eq!(&old[..2], &[1, 3]);
    assert_eq!(&old[2..10], &(u64::MAX - 1).to_be_bytes());
    let new = control::encode_packet(
        id,
        MediaChannel::Video,
        StreamControlProfile::StreamV2,
        nz(u64::MAX),
        &bytes,
    );
    assert_eq!(new.len(), 22);
    assert_eq!(&new[..2], &[2, 3]);
    assert_eq!(&new[2..10], &(u64::MAX - 1).to_be_bytes());
    assert_eq!(&new[10..18], &u64::MAX.to_be_bytes());
    let packet = control::decode_packet(&new).unwrap();
    assert_eq!(packet.revision, nz(u64::MAX));
    assert_eq!(packet.payload, bytes);
    assert!(control::decode_datagram(&new).is_err());
    for len in 0..18 {
        assert!(control::decode_packet(&new[..len]).is_err());
    }
    let mut zero = new.clone();
    zero[10..18].fill(0);
    assert!(control::decode_packet(&zero).is_err());
    zero = new;
    zero[1] = 2;
    assert!(control::decode_packet(&zero).is_err());
}
#[test]
fn strict_stream_header_preserves_fragment_tail_and_legacy_rejection() {
    let context = context();
    let header = control::tcp_header_for(
        &context,
        MediaChannel::Rtsp,
        StreamControlProfile::StreamV2,
        nz(2),
    )
    .unwrap();
    let mut bytes = header.clone();
    bytes.extend([0, 3, 255]);
    let mut chunks = [
        bytes[..2].to_vec(),
        bytes[2..7].to_vec(),
        bytes[7..].to_vec(),
    ]
    .into_iter();
    let (parsed, tail) =
        control::read_header_for(StreamControlProfile::StreamV2, || Ok(chunks.next())).unwrap();
    parsed.header.validate_for(&context).unwrap();
    assert_eq!(parsed.revision, nz(2));
    assert_eq!(tail, [0, 3, 255]);
    let mut chunks = Some(header).into_iter();
    assert!(control::read_header(|| Ok(chunks.next())).is_err());
    let mut cases = vec![
        r#"{"schema_version":2,"media_id":1,"generation":1,"channel":"rtsp"}"#.to_string(),
        r#"{"schema_version":2,"media_id":1,"generation":1,"stream_revision":2,"stream_revision":2,"channel":"rtsp"}"#.to_string(),
        r#"{"schema_version":2,"media_id":1,"generation":1,"stream_revision":2,"stream_\u0072evision":2,"channel":"rtsp"}"#.to_string(),
    ];
    let base = serde_json::json!({"schema_version":2,"media_id":1,"generation":1,"stream_revision":2,"channel":"rtsp"});
    for (field, value) in [
        ("schema_version", serde_json::json!(1)),
        ("schema_version", serde_json::json!("2")),
        ("stream_revision", serde_json::json!(0)),
        ("extra", serde_json::json!(1)),
    ] {
        let mut value_copy = base.clone();
        value_copy[field] = value;
        cases.push(value_copy.to_string());
    }
    for json in cases {
        let mut framed = (json.len() as u32).to_be_bytes().to_vec();
        framed.extend(json.as_bytes());
        let mut chunks = Some(framed).into_iter();
        assert!(
            control::read_header_for(StreamControlProfile::StreamV2, || Ok(chunks.next())).is_err(),
            "{json}"
        );
    }
}
#[test]
fn queued_payload_keeps_enqueue_revision_and_cancel_cannot_reopen_it() {
    let counters = Counters::default();
    let old = PacketQueue::for_revision(MediaChannel::Video, nz(1));
    let current = PacketQueue::for_revision(MediaChannel::Video, nz(2));
    let stop = Stop::default();
    old.push(b"queued-before-switch".to_vec(), &counters);
    current.push(b"new".to_vec(), &counters);
    assert_eq!(old.pop(&stop, &counters).unwrap().revision, nz(1));
    assert_eq!(current.pop(&stop, &counters).unwrap().revision, nz(2));
    old.push(b"discard-on-join".to_vec(), &counters);
    stop.cancel();
    old.clear();
    old.push(b"cannot-revive".to_vec(), &counters);
    assert!(old.pop(&stop, &counters).is_none());
    let next_stop = Stop::default();
    current.push(b"still-live".to_vec(), &counters);
    let packet = current.pop(&next_stop, &counters).unwrap();
    assert_eq!(packet.revision, nz(2));
    assert_eq!(packet.bytes, b"still-live");
}
