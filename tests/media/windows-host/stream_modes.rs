// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use crate::observation::{Observation, Scanner};

fn identity(event: &str, round: u64) -> Value {
    json!({"event":event,"round":round,"output":r"\\.\DISPLAY1","adapter":"0:123",
        "encoder":"libx264","backend":"software"})
}
fn begin(round: u64) -> Value {
    json!({"event":"begin","round":round,"output":r"\\.\DISPLAY1","count":5})
}
fn tuple(round: u64, fps: u32, accepted: bool) -> Value {
    let mut v = identity("tuple", round);
    v["codec"] = json!("h264");
    v.as_object_mut().unwrap().extend(json!({"width":1280,"height":720,"fps":fps,
        "bit_depth":8,"hdr":false,"accepted":accepted,"stage":if accepted {"idr"} else {"configure"},
        "bitrate_bps":if accepted {8000000} else {0}}).as_object().unwrap().clone());
    v
}
fn end(round: u64) -> Value {
    let mut v = identity("end", round);
    v.as_object_mut().unwrap().extend(
        json!({"count":5,"complete":true,"baseline":true})
            .as_object()
            .unwrap()
            .clone(),
    );
    v
}
fn feed(m: &mut StreamModes, v: Value) {
    m.feed(&format!("OREACH_STREAM_PROBE_V1 {v}"));
}
fn full(m: &mut StreamModes, round: u64, hole: u32) {
    feed(m, begin(round));
    // tuple 结果按键收集，允许完整重排，但重复项或缺项均失败。
    for fps in [120, 60, 144, 30, 90] {
        feed(m, tuple(round, fps, fps != hole));
    }
    feed(m, end(round));
}
#[test]
fn complete_round_is_atomic_and_holes_shrink_v1() {
    let mut m = StreamModes::default();
    feed(&mut m, begin(1));
    for fps in RATES {
        feed(&mut m, tuple(1, fps, true));
        assert!(m.ready().is_none());
    }
    feed(&mut m, end(1));
    assert_eq!(m.ready().unwrap().max_fps(), 144);
    full(&mut m, 2, 90);
    assert_eq!(m.ready().unwrap().max_fps(), 60);
    full(&mut m, 3, 60);
    assert_eq!(m.ready().unwrap().max_fps(), 30);
    full(&mut m, 4, 30);
    assert!(m.ready().is_none());
    assert!(m.failed());
}
#[test]
fn legacy_h264_events_without_codec_remain_accepted() {
    let mut modes = StreamModes::default();
    feed(&mut modes, begin(1));
    for fps in RATES {
        let mut item = tuple(1, fps, true);
        item.as_object_mut().unwrap().remove("codec");
        feed(&mut modes, item);
    }
    feed(&mut modes, end(1));
    assert_eq!(modes.ready().unwrap().max_fps(), 144);
    assert_eq!(modes.diagnostics()["table"]["max_fps"], 144);
    assert_eq!(
        modes.diagnostics()["table"]["implementation"],
        "libx264 [software]"
    );
}

#[test]
fn codec_identity_cannot_cross_adapters() {
    let mut modes = StreamModes::default();
    let mut start = begin(1);
    start["count"] = json!(10);
    feed(&mut modes, start);
    for fps in RATES {
        feed(&mut modes, tuple(1, fps, true));
    }
    let mut other = tuple(1, 30, true);
    other["codec"] = json!("hevc");
    other["encoder"] = json!("hevc_nvenc");
    other["backend"] = json!("nvenc");
    other["adapter"] = json!("0:456");
    feed(&mut modes, other);
    assert!(modes.failed());
    assert!(modes.ready().is_none());
}

#[test]
fn advanced_codecs_publish_only_successful_exact_modes() {
    let mut modes = StreamModes::default();
    let mut start = begin(1);
    start["count"] = json!(15);
    feed(&mut modes, start);
    for (codec, name, backend) in [
        ("h264", "libx264", "software"),
        ("hevc", "hevc_nvenc", "nvenc"),
        ("av1", "av1_nvenc", "nvenc"),
    ] {
        for fps in RATES {
            let accepted = codec == "h264" || (codec == "hevc" && fps == 60);
            let mut item = tuple(1, fps, accepted);
            item["codec"] = json!(codec);
            item["encoder"] = json!(name);
            item["backend"] = json!(backend);
            feed(&mut modes, item);
        }
    }
    let mut finish = end(1);
    finish["count"] = json!(15);
    feed(&mut modes, finish);
    let selected = modes.ready_all();
    let hevc = selected
        .iter()
        .find(|encoder| encoder.codec() == oreach_media_api::VideoCodec::Hevc)
        .unwrap();
    assert_eq!(hevc.modes, [(1280, 720, 60)]);
    assert!(crate::codecs(hevc)
        .iter()
        .all(|capability| capability.hardware));
    let av1 = selected
        .iter()
        .find(|encoder| encoder.codec() == oreach_media_api::VideoCodec::Av1)
        .unwrap();
    assert!(crate::codecs(av1).is_empty());
}

#[test]
fn display_and_compatibility_sizes_keep_their_own_frame_rates() {
    let mut modes = StreamModes::default();
    let mut start = begin(1);
    start["count"] = json!(10);
    feed(&mut modes, start);
    for fps in RATES {
        feed(&mut modes, tuple(1, fps, true));
        let mut native = tuple(1, fps, fps <= 60);
        native["width"] = json!(1920);
        native["height"] = json!(1080);
        feed(&mut modes, native);
    }
    let mut finish = end(1);
    finish["count"] = json!(10);
    feed(&mut modes, finish);
    assert_eq!(
        modes.ready().unwrap().modes,
        [(1280, 720, 144), (1920, 1080, 60)]
    );
}

#[test]
fn missing_duplicate_mismatch_future_and_reordered_end_fail_closed() {
    for case in 0..8 {
        let mut m = StreamModes::default();
        full(&mut m, 1, 0);
        feed(&mut m, begin(2));
        assert!(m.ready().is_none());
        for fps in RATES {
            if case == 0 && fps == 90 {
                continue;
            }
            let mut v = tuple(2, fps, true);
            if fps == 90 {
                match case {
                    1 => feed(&mut m, v.clone()),
                    2 => v["backend"] = json!("nvenc"),
                    3 => v["width"] = json!(1920),
                    4 => v["round"] = json!(3),
                    5 => v["stage"] = json!("configure"),
                    6 => v["pin"] = json!("secret"),
                    7 => feed(&mut m, end(2)),
                    _ => (),
                }
            }
            feed(&mut m, v);
        }
        feed(&mut m, end(2));
        assert!(m.ready().is_none(), "case={case}");
        assert!(m.failed());
    }
}
#[test]
fn old_round_cannot_restore_after_reprobe_failure_or_restart() {
    let mut m = StreamModes::default();
    full(&mut m, 2, 120);
    full(&mut m, 1, 0);
    assert_eq!(m.ready().unwrap().max_fps(), 90);
    m.invalidate("stopping");
    feed(&mut m, end(2));
    assert!(m.ready().is_none());
    let fresh = StreamModes::default();
    assert!(fresh.ready().is_none());
    full(&mut m, 3, 0);
    m.selection_changed(SelectedEncoder::from_probe("h264_nvenc [nvenc]").as_ref());
    assert!(m.ready().is_none());
}
#[test]
fn stream_requires_same_round_revision_identity_and_actual_parameters() {
    for wrong in 0..7 {
        let mut m = StreamModes::default();
        full(&mut m, 1, 0);
        m.feed(r#"OREACH_STREAM_CONFIG_V1 {"event":"begin","round":1,"revision":1}"#);
        let mut v = identity("configured", 1);
        v["codec"] = json!("h264");
        v.as_object_mut().unwrap().extend(
            json!({"revision":1,"width":1280,"height":720,"fps":120,
            "fps_num":120,"fps_den":1,"bitrate_bps":4908000,"bit_depth":8,"hdr":false,
            "stage":"session_created"})
            .as_object()
            .unwrap()
            .clone(),
        );
        match wrong {
            1 => v["revision"] = json!(2),
            2 => v["adapter"] = json!("0:124"),
            3 => v["bitrate_bps"] = json!(0),
            4 => v["fps_num"] = json!(60),
            5 => v["stage"] = json!("launch"),
            6 => v["round"] = json!(2),
            _ => (),
        }
        m.feed(&format!("OREACH_STREAM_CONFIG_V1 {v}"));
        assert_eq!(m.stream.is_some(), wrong == 0);
        if wrong == 0 {
            m.feed(r#"OREACH_STREAM_CONFIG_V1 {"event":"begin","round":1,"revision":2}"#);
            assert!(m.stream.is_none());
            m.feed(&format!("OREACH_STREAM_CONFIG_V1 {v}"));
            assert!(m.stream.is_none());
            m.feed(r#"OREACH_STREAM_CONFIG_V1 {"event":"failed","round":1,"revision":2}"#);
            assert!(m.ready().is_none());
        }
    }
}
#[test]
fn scanner_requires_v2_stdout_and_complete_lines() {
    let events = std::iter::once(begin(1))
        .chain(RATES.into_iter().map(|f| tuple(1, f, true)))
        .chain(std::iter::once(end(1)))
        .map(|v| format!("OREACH_STREAM_PROBE_V1 {v}\n"))
        .collect::<String>();
    for legacy in [true, false] {
        let mut scanner = Scanner::default();
        let mut out = Observation::default();
        scanner.feed(
            if legacy {
                b"OREACH_HOST_INTEGRATION_V1\n"
            } else {
                b"OREACH_HOST_INTEGRATION_V2\n"
            },
            true,
            &mut out,
        );
        scanner.feed(events.as_bytes(), false, &mut out);
        assert!(out.ready_encoder().unwrap().is_none());
        // 任意分包后只有结束行的换行使整轮可见。
        for byte in events.as_bytes().split_last().unwrap().1 {
            scanner.feed(&[*byte], true, &mut out);
            assert!(out.ready_encoder().unwrap().is_none());
        }
        scanner.feed(b"\n", true, &mut out);
        assert_eq!(out.ready_encoder().unwrap().is_some(), !legacy);
    }
}
#[test]
fn real_baseline_and_lifecycle_failures_are_not_hidden_by_candidates() {
    let mut scanner = Scanner::default();
    let mut out = Observation::default();
    scanner.feed(
        b"OREACH_HOST_INTEGRATION_V2\nFound H.264 encoder: libx264 [software]\n",
        true,
        &mut out,
    );
    scanner.feed(
        format!("OREACH_STREAM_PROBE_V1 {}\n", begin(1)).as_bytes(),
        true,
        &mut out,
    );
    scanner.feed(b"Error: Could not encode video packet\n", true, &mut out);
    assert!(!out.runtime_capture_failed);
    full(&mut out.modes, 2, 0);
    scanner.feed(b"Error: Could not encode video packet\n", true, &mut out);
    assert!(out.ready_encoder().is_err());
    assert!(out.modes.ready().is_none());
}
#[test]
fn deadline_and_overflow_remove_published_evidence() {
    let mut m = StreamModes::default();
    feed(&mut m, begin(1));
    m.pending.as_mut().unwrap().started = Instant::now() - Duration::from_secs(31);
    assert!(m.failed());
    let mut scanner = Scanner::default();
    let mut out = Observation::default();
    full(&mut out.modes, 1, 0);
    scanner.feed(&vec![b'x'; 4097], true, &mut out);
    assert!(out.modes.ready().is_none());
}

#[test]
fn stopped_process_cannot_refill_from_late_pipe_output() {
    let mut m = StreamModes::default();
    full(&mut m, 1, 0);
    m.retire("stopping");
    full(&mut m, 2, 0);
    assert!(m.ready().is_none());
    assert!(m.failed());
}
