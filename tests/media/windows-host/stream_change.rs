// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use crate::observation::{Observation, Scanner};
use std::sync::atomic::{AtomicBool, Ordering};
struct Guard(AtomicBool);
impl Cancellation for Guard {
    fn cancel(&self) {
        self.0.store(true, Ordering::Release);
    }
    fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
}
impl LeaseGuard for Guard {
    fn validate(&self, _: &LeaseDescriptor) -> MediaResult<()> {
        if self.is_cancelled() {
            Err(cancelled())
        } else {
            Ok(())
        }
    }
}
fn nz(v: u64) -> NonZeroU64 {
    NonZeroU64::new(v).unwrap()
}
fn context() -> MediaContext {
    MediaContext {
        media_id: MediaSessionId(nz(42)),
        wire_media_id: WireMediaId(nz(77)),
        session_id: "approved".into(),
        generation: Generation(nz(1)),
    }
}
fn options(budget: u32) -> StreamOptions {
    serde_json::from_value(
        json!({"width":1280,"height":720,"fps":30,"bitrate_kbps":budget,
        "codec":"h264","bit_depth":8,"hdr":false,"audio":"stereo","packet_size":1024}),
    )
    .unwrap()
}
fn host(serial: u64, revision: u64) -> Value {
    json!({"source":"sunshine_encoder_session","process_instance":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        "session_serial":serial,"config_revision":revision,"probe_round":serial,"encoder":"libx264","backend":"software",
        "rtsp_budget_kbps":14000,"rtsp_encoder_bitrate_kbps":11800,
        "accepted":{"width":1280,"height":720,"fps":30,"encoder_bitrate_bps":11800000},
        "actual":{"width":1280,"height":720,"fps_num":30,"fps_den":1,"encoder_bitrate_bps":11800000},"first_idr_pts_us":null})
}
fn event(
    seq: u64,
    kind: &str,
    serial: u64,
    revision: u64,
    permit: Option<&StreamRequestId>,
    observation: Value,
) -> String {
    json!({"event":kind,"process_instance":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","sequence":seq,
        "session_serial":serial,"stream_revision":revision,"permit_id":permit,"observation":observation}).to_string()
}
fn state() -> StreamState {
    let mut s = StreamState::new("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb".into());
    s.initialize(
        context(),
        Arc::new(
            SessionLease::from_authenticated(
                LeaseDescriptor {
                    id: "approved".into(),
                    peer_device_id: "peer".into(),
                    generation: Generation(nz(1)),
                },
                Arc::new(Guard(AtomicBool::new(false))),
            )
            .unwrap(),
        ),
    );
    assert!(matches!(
        s.feed(&event(1, "allocated", 1, 1, None, Value::Null)),
        Effect::Clear
    ));
    assert!(matches!(
        s.feed(&event(2, "configured", 1, 1, None, host(1, 1))),
        Effect::None
    ));
    s
}
fn prepare(s: &mut StreamState, from: u64, to: u64) -> StreamPermit {
    s.arm(StreamPrepare {
        key: StreamKey {
            context: context(),
            request_id: Some(StreamRequestId::new(format!("{to:032x}")).unwrap()),
            revision: nz(to),
        },
        from_revision: nz(from),
        options: options(if to == 2 { 14000 } else { 8000 }),
        display_id: None,
    })
    .unwrap()
}
#[test]
fn expected_disconnect_preserves_process_collector_but_clears_stream() {
    let mut s = state();
    let permit = prepare(&mut s, 1, 2);
    let mut seen = Observation {
        integration: true,
        integration3: true,
        stream: s,
        ..Default::default()
    };
    let mut scanner = Scanner::default();
    let message = event(
        3,
        "disconnected",
        1,
        1,
        Some(&permit.permit_id),
        Value::Null,
    );
    scanner.feed(
        format!("OREACH_STREAM_SESSION_V2 {message}\n").as_bytes(),
        true,
        &mut seen,
    );
    assert_eq!(seen.disconnected, 0);
    assert!(seen.stream.current.as_ref().unwrap().receipt.is_none());
    seen.modes.feed(r#"OREACH_STREAM_PROBE_V1 {"event":"begin","round":2,"output":"\\\\.\\DISPLAY1","count":5}"#);
    assert!(seen.modes.probing());
    // 完全重复的同序号观察不被当成第二次物理断开。
    scanner.feed(
        format!("OREACH_STREAM_SESSION_V2 {message}\n").as_bytes(),
        true,
        &mut seen,
    );
    assert_eq!(seen.disconnected, 0);
}
#[test]
fn wrong_serial_or_window_external_disconnect_is_terminal() {
    for serial in [1, 2] {
        let mut s = state();
        let p = prepare(&mut s, 1, 2);
        let permit = if serial == 1 {
            None
        } else {
            Some(&p.permit_id)
        };
        assert!(matches!(
            s.feed(&event(3, "disconnected", serial, 1, permit, Value::Null)),
            Effect::Disconnect
        ));
        assert!(s.health().is_err());
    }
}
#[test]
fn expired_prepare_preserves_old_stream_until_it_really_disconnects() {
    let mut s = state();
    let p = prepare(&mut s, 1, 2);
    s.expected.as_mut().unwrap().deadline = Instant::now() - Duration::from_millis(1);
    assert!(s.health().is_ok());
    assert!(matches!(
        s.feed(&event(
            3,
            "disconnected",
            1,
            1,
            Some(&p.permit_id),
            Value::Null
        )),
        Effect::Disconnect
    ));
}
#[test]
fn joined_slot_and_drain_are_required_before_new_allocation() {
    let mut s = state();
    let p = prepare(&mut s, 1, 2);
    assert!(s.observe(&p).unwrap().is_none());
    assert!(matches!(
        s.feed(&event(
            3,
            "allocated",
            2,
            2,
            Some(&p.permit_id),
            Value::Null
        )),
        Effect::Failed
    ));
}
#[test]
fn two_switches_keep_context_and_require_distinct_serials() {
    let mut s = state();
    let mut sequence = 2;
    for (from, to) in [(1, 2), (2, 3)] {
        let p = prepare(&mut s, from, to);
        s.expected.as_mut().unwrap().draining = true;
        sequence += 1;
        assert!(matches!(
            s.feed(&event(
                sequence,
                "disconnected",
                from,
                from,
                Some(&p.permit_id),
                Value::Null
            )),
            Effect::Quiescent
        ));
        sequence += 1;
        assert!(matches!(
            s.feed(&event(
                sequence,
                "joined",
                from,
                from,
                Some(&p.permit_id),
                Value::Null
            )),
            Effect::Quiescent
        ));
        sequence += 1;
        assert!(matches!(
            s.feed(&event(
                sequence,
                "allocated",
                to,
                to,
                Some(&p.permit_id),
                Value::Null
            )),
            Effect::Clear
        ));
        sequence += 1;
        s.feed(&event(
            sequence,
            "configured",
            to,
            to,
            Some(&p.permit_id),
            host(to, to),
        ));
        let observed = s.observe(&p).unwrap().unwrap();
        assert_eq!(observed.host.session_serial, nz(to));
        assert_eq!(observed.permit.key.context, context());
        s.expected = None;
    }
}
#[test]
fn old_configured_cannot_claim_new_stream_and_stop_cannot_revive() {
    let mut s = state();
    let p = prepare(&mut s, 1, 2);
    s.expected.as_mut().unwrap().draining = true;
    s.feed(&event(3, "joined", 1, 1, Some(&p.permit_id), Value::Null));
    s.feed(&event(
        4,
        "allocated",
        2,
        2,
        Some(&p.permit_id),
        Value::Null,
    ));
    s.feed(&event(5, "configured", 1, 1, None, host(1, 99)));
    assert!(s.observe(&p).unwrap().is_none());
    s.retire();
    s.feed(&event(
        6,
        "configured",
        2,
        2,
        Some(&p.permit_id),
        host(2, 2),
    ));
    assert!(s.observe(&p).is_err());
}
#[test]
fn drain_then_encoder_failure_and_timeout_are_terminal() {
    for timeout in [false, true] {
        let mut s = state();
        let p = prepare(&mut s, 1, 2);
        s.expected.as_mut().unwrap().draining = true;
        s.feed(&event(3, "joined", 1, 1, Some(&p.permit_id), Value::Null));
        if timeout {
            s.expected.as_mut().unwrap().deadline = Instant::now() - Duration::from_millis(1);
        } else {
            s.feed(&event(4, "failed", 1, 1, Some(&p.permit_id), Value::Null));
        }
        assert!(s.health().is_err());
    }
}
#[test]
fn receipt_never_fills_missing_actual_from_request() {
    let mut v = host(2, 2);
    v["actual"]["encoder_bitrate_bps"] = Value::Null;
    let receipt: HostStreamReceiptV2 = serde_json::from_value(v).unwrap();
    assert!(!receipt.matches_requested(&options(14000)));
}
