// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;
use serde::{de::DeserializeOwned, Serialize};
use serde_json::{json, Value};
use std::{num::NonZeroU64, sync::Arc};

fn samples() -> Vec<Value> {
    serde_json::from_str(include_str!("../schema/stream-v2-examples.json")).unwrap()
}

fn roundtrip<T: DeserializeOwned + Serialize + PartialEq + std::fmt::Debug>(value: Value) -> T {
    let decoded: T = serde_json::from_value(value.clone()).unwrap();
    assert_eq!(serde_json::to_value(&decoded).unwrap(), value);
    decoded
}

fn applied() -> StreamStatusV2 {
    let sample = samples()
        .into_iter()
        .find(|sample| sample["value"]["outcome"] == "applied")
        .unwrap();
    serde_json::from_value(sample["value"].clone()).unwrap()
}

#[test]
fn independent_v2_examples_match_rust_and_semantic_contract() {
    for sample in samples() {
        let value = sample["value"].clone();
        match sample["type"].as_str().unwrap() {
            "StreamChangeRequestV2" => roundtrip::<StreamChangeRequestV2>(value)
                .validate()
                .unwrap(),
            "StreamStatusRequestV2" => roundtrip::<StreamStatusRequestV2>(value)
                .validate()
                .unwrap(),
            "StreamStatusV2" => roundtrip::<StreamStatusV2>(value).validate().unwrap(),
            other => panic!("未知v2样例：{other}"),
        }
    }
}

#[test]
fn versions_ids_unknown_fields_and_required_nulls_stay_strict() {
    let values = samples();
    let request = values[0]["value"].clone();
    let mut wrong = request.clone();
    wrong["schema_version"] = json!(1);
    assert!(serde_json::from_value::<StreamChangeRequestV2>(wrong).is_err());
    assert!(serde_json::from_value::<VersionRequest>(json!({"schema_version": 2})).is_err());
    for bad in [
        "",
        "A123456789abcdef0123456789abcdef",
        "g123456789abcdef0123456789abcdef",
    ] {
        let mut wrong = request.clone();
        wrong["request_id"] = json!(bad);
        assert!(serde_json::from_value::<StreamChangeRequestV2>(wrong).is_err());
    }
    let mut wrong = request.clone();
    wrong["expected_stream_revision"] = json!(0);
    assert!(serde_json::from_value::<StreamChangeRequestV2>(wrong).is_err());
    let mut wrong = request;
    wrong["observed"] = json!({});
    assert!(serde_json::from_value::<StreamChangeRequestV2>(wrong).is_err());
    let status = serde_json::to_value(applied()).unwrap();
    for field in ["applied_revision", "remaining_ms", "error"] {
        let mut wrong = status.clone();
        wrong.as_object_mut().unwrap().remove(field);
        assert!(serde_json::from_value::<StreamStatusV2>(wrong).is_err());
    }
    let mut wrong = status;
    wrong["target"]["schema_version"] = json!(2);
    assert!(serde_json::from_value::<StreamStatusV2>(wrong).is_err());
}

#[test]
fn missing_actual_output_or_same_frame_never_becomes_applied() {
    let complete = applied();
    complete.validate().unwrap();
    for missing in 0..7 {
        let mut value = complete.clone();
        match missing {
            0 => value.observed.host = None,
            1 => value.observed.host.as_mut().unwrap().actual.fps_num = None,
            2 => {
                value
                    .observed
                    .host
                    .as_mut()
                    .unwrap()
                    .actual
                    .encoder_bitrate_bps = None
            }
            3 => value.observed.decoder = None,
            4 => value.observed.first_presented = None,
            5 => {
                value
                    .observed
                    .first_presented
                    .as_mut()
                    .unwrap()
                    .decoder_serial = NonZeroU64::new(2).unwrap()
            }
            _ => value.observed.first_presented.as_mut().unwrap().frame_index += 1,
        }
        assert!(value.validate().is_err());
    }
    let mut value = complete;
    value
        .observed
        .host
        .as_mut()
        .unwrap()
        .actual
        .encoder_bitrate_bps = Some(14_000_000);
    assert!(
        value.validate().is_err(),
        "用户网络预算不能冒充归一后的编码目标"
    );
}

#[test]
fn rational_fps_and_large_frame_identity_are_preserved() {
    let mut value = applied();
    let host = value.observed.host.as_mut().unwrap();
    host.actual.fps_num = Some(30_000);
    host.actual.fps_den = Some(1000);
    let index = (1u64 << 60) + 7;
    value.observed.decoder.as_mut().unwrap().frame_index = index;
    value.observed.first_presented.as_mut().unwrap().frame_index = index;
    value.validate().unwrap();
    value.observed.host.as_mut().unwrap().actual.fps_num = Some(29_970);
    assert!(value.validate().is_err());
}

#[test]
fn pending_and_late_measured_values_cannot_claim_success() {
    let mut value = applied();
    value.outcome = StreamOutcomeV2::Pending;
    assert!(value.validate().is_err());
    value.applied_revision = None;
    value.phase = StreamPhaseV2::AwaitingReceipts;
    value.observed.measured = Some(MeasuredStreamV2 {
        stream_revision: NonZeroU64::new(1).unwrap(),
        frames: 60,
        window_us: NonZeroU64::new(2_000_000).unwrap(),
        presented_fps: 30.0,
    });
    assert!(value.validate().is_err());
}

#[test]
fn unsupported_options_do_not_change_the_original_start_contract() {
    let request: StreamChangeRequestV2 =
        serde_json::from_value(samples()[0]["value"].clone()).unwrap();
    assert!(request.supported_options(&request.options));
    let mut changed = request.clone();
    for bitrate in [2000, 20000, 20001, 30000, 100000, 500000] {
        changed.options.bitrate_kbps = bitrate;
        changed.validate().unwrap();
        assert!(changed.supported_options(&request.options));
    }
    for bitrate in [1999, 500001] {
        changed.options.bitrate_kbps = bitrate;
        assert!(!changed.supported_options(&request.options));
    }
    changed = request.clone();
    changed.options.audio = AudioMode::Muted;
    assert!(!changed.supported_options(&request.options));
    changed = request.clone();
    changed.options.width = 1920;
    changed.options.height = 1080;
    changed.options.validate().unwrap();
    assert!(changed.supported_options(&request.options));
    changed.options.width = 0;
    assert!(!changed.supported_options(&request.options));
    assert_eq!(
        StreamControlProfile::default(),
        StreamControlProfile::Legacy
    );
    let adapters = StreamAdaptersV2::default();
    assert!(adapters.host.is_none() && adapters.client.is_none());
    assert!(adapters.route.is_none() && adapters.observation.is_none());
}

struct RouteAlive;
impl Cancellation for RouteAlive {
    fn cancel(&self) {}
    fn is_cancelled(&self) -> bool {
        false
    }
}
impl RouteResource for RouteAlive {
    fn validate(&self, _: &RouteDescriptor) -> MediaResult<()> {
        Ok(())
    }
}

fn route() -> Arc<RouteLease> {
    let one = NonZeroU64::new(1).unwrap();
    let descriptor = RouteDescriptor {
        schema_version: SchemaVersion,
        route_id: RouteId(one),
        context: MediaContext {
            media_id: MediaSessionId(one),
            wire_media_id: WireMediaId(one),
            session_id: "session-original".into(),
            generation: Generation(one),
        },
        kind: RouteKind::Quic,
        endpoint: LocalGameStreamEndpoint::from_base("127.0.0.1".parse().unwrap(), 47989).unwrap(),
        max_datagram_size: Some(1200),
    };
    Arc::new(RouteLease::new(descriptor, Arc::new(RouteAlive)).unwrap())
}

#[test]
fn route_join_proof_binds_resource_identity_and_new_revision() {
    let route = route();
    let other =
        Arc::new(RouteLease::new(route.descriptor().clone(), Arc::new(RouteAlive)).unwrap());
    let one = NonZeroU64::new(1).unwrap();
    let mut key = StreamKey {
        context: route.descriptor().context.clone(),
        request_id: Some(StreamRequestId::new("a".repeat(32)).unwrap()),
        revision: NonZeroU64::new(2).unwrap(),
    };
    let proof = RouteQuiescent::after_join(route.clone(), one).unwrap();
    assert!(proof.consume_for(&other, &key).is_err());
    let proof = RouteQuiescent::after_join(route.clone(), one).unwrap();
    assert_eq!(proof.consume_for(&route, &key).unwrap(), one);
    key.revision = one;
    let proof = RouteQuiescent::after_join(route.clone(), one).unwrap();
    assert!(proof.consume_for(&route, &key).is_err());
}

#[allow(dead_code)]
fn object_safe_extensions(
    _: &dyn HostStreamControl,
    _: &dyn ClientStreamControl,
    _: &dyn RouteStreamControl,
    _: &dyn ClientStreamObservation,
) {
}

#[test]
fn stopped_without_change_preserves_pending_cleanup_and_closed_identity() {
    let mut status = applied();
    status.outcome = StreamOutcomeV2::Stopped;
    status.phase = StreamPhaseV2::Stopping;
    status.applied_revision = None;
    status.request_id = None;
    status.requested = None;
    status.from_stream_revision = None;
    status.to_stream_revision = None;
    status.current_stream_usable = false;
    status.cleanup_pending = true;
    status.remaining_ms = None;
    status.observed = StreamObservationsV2::empty();
    status.capability.can_change_current = false;
    status.capability.reason = Some(StreamErrorCodeV2::SessionStopping);
    status.validate().unwrap();
    status.cleanup_pending = false;
    assert!(status.validate().is_err());
    status.phase = StreamPhaseV2::Closed;
    status.validate().unwrap();
    status.current_stream_usable = true;
    assert!(status.validate().is_err());
}
