// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;
use serde::{de::DeserializeOwned, Serialize};
use serde_json::{json, Value};
use std::{net::IpAddr, num::NonZeroU64};

fn roundtrip<T: DeserializeOwned + Serialize + PartialEq + std::fmt::Debug>(value: Value) {
    let decoded: T = serde_json::from_value(value.clone()).expect("样例必须可反序列化");
    let encoded = serde_json::to_value(&decoded).unwrap();
    let again: T = serde_json::from_value(encoded).unwrap();
    assert_eq!(again, decoded);
}

#[test]
fn examples_match_rust_dtos() {
    let samples: Vec<Value> =
        serde_json::from_str(include_str!("../schema/examples.json")).unwrap();
    for sample in samples {
        let value = sample["value"].clone();
        match sample["type"].as_str().unwrap() {
            "VersionRequest" => roundtrip::<VersionRequest>(value),
            "MediaCapabilities" => roundtrip::<MediaCapabilities>(value),
            "HostPrepareRequest" => roundtrip::<HostPrepareRequest>(value),
            "ClientStartRequest" => roundtrip::<ClientStartRequest>(value),
            "OperationAccepted" => roundtrip::<OperationAccepted>(value),
            "PairingPin" => roundtrip::<PairingPin>(value),
            "InputBatchRequest" => {
                let decoded: InputBatchRequest = serde_json::from_value(value.clone()).unwrap();
                decoded.validate().unwrap();
                roundtrip::<InputBatchRequest>(value);
            }
            "InputAccepted" => roundtrip::<InputAccepted>(value),
            "MediaTarget" => roundtrip::<MediaTarget>(value),
            "MediaSnapshot" => roundtrip::<MediaSnapshot>(value),
            "EventsRequest" => roundtrip::<EventsRequest>(value),
            "EventsResponse" => roundtrip::<EventsResponse>(value),
            "CancelRequest" => roundtrip::<CancelRequest>(value),
            "OperationReceipt" => roundtrip::<OperationReceipt>(value),
            "RequestFailure" => roundtrip::<RequestFailure>(value),
            "PairingMessage" => roundtrip::<PairingMessage>(value),
            "NativeClientConfiguration" => roundtrip::<NativeClientConfiguration>(value),
            "NativePairRequest" => roundtrip::<NativePairRequest>(value),
            "ListAppsResponse" => roundtrip::<ListAppsResponse>(value),
            "NativeLaunchRequest" => roundtrip::<NativeLaunchRequest>(value),
            "HostPrepared" => roundtrip::<HostPrepared>(value),
            "NativeHostPrepare" => roundtrip::<NativeHostPrepare>(value),
            "NativeHostArm" => roundtrip::<NativeHostArm>(value),
            "NativeAttemptRequest" => roundtrip::<NativeAttemptRequest>(value),
            "TcpRouteHeader" => roundtrip::<TcpRouteHeader>(value),
            "RouteOpenRequest" => roundtrip::<RouteOpenRequest>(value),
            "MediaStatistics" => roundtrip::<MediaStatistics>(value),
            "RoleCapabilities" => roundtrip::<RoleCapabilities>(value),
            "MediaEvent" => roundtrip::<MediaEvent>(value),
            name => panic!("新增样例类型须增加 Rust 验证：{name}"),
        }
    }
}

#[test]
fn reject_bad_version_zero_id_missing_nullable_and_pin() {
    assert!(serde_json::from_value::<VersionRequest>(json!({"schema_version":2})).is_err());
    assert!(serde_json::from_value::<MediaTarget>(
        json!({"schema_version":1,"media_id":0,"generation":1})
    )
    .is_err());
    assert!(serde_json::from_value::<AppSelection>(json!({"app_name":"Desktop"})).is_err());
    assert!(
        serde_json::from_value::<VersionRequest>(json!({"schema_version":1,"pointer":1})).is_err()
    );
    for pin in ["123", "12345", "１２３４", "a234"] {
        assert!(SecretPin::new(pin.into()).is_err());
    }
    assert!(!format!("{:?}", SecretPin::new("1234".into()).unwrap()).contains("1234"));
}

#[test]
fn endpoint_mapping_and_real_input_boundaries() {
    let address: IpAddr = "127.0.0.1".parse().unwrap();
    let endpoint = LocalGameStreamEndpoint::from_base(address, 47989).unwrap();
    assert_eq!(
        endpoint.ports,
        ChannelPorts {
            http: 47989,
            https: 47984,
            rtsp: 48010,
            video: 47998,
            control: 47999,
            audio: 48000
        }
    );
    assert!(LocalGameStreamEndpoint::from_base("192.0.2.1".parse().unwrap(), 47989).is_err());
    assert!(ChannelPorts::from_base(5).is_err());
    assert!(ChannelPorts::from_base(65515).is_err());
    let mut wrong = endpoint;
    wrong.ports.audio = 48002;
    assert!(wrong.validate().is_err());
    let id = NonZeroU64::new(1).unwrap();
    let mut batch = InputBatchRequest {
        schema_version: SchemaVersion,
        media_id: MediaSessionId(id),
        generation: Generation(id),
        events: vec![InputEvent::ReleaseAll {}],
    };
    batch.validate().unwrap();
    batch.events = vec![InputEvent::ReleaseAll {}; 33];
    assert!(batch.validate().is_err());
    batch.events = vec![InputEvent::Utf8Text {
        text: "你".repeat(342),
    }];
    assert!(batch.validate().is_err());
    batch.events = vec![InputEvent::MouseAbsolute {
        x: f32::NAN,
        y: 0.0,
        reference_width: 1280,
        reference_height: 720,
    }];
    assert!(batch.validate().is_err());
}

// 类型检查即验证所有后端可作为 trait object；不创建占位后端。
#[allow(dead_code, clippy::too_many_arguments)]
fn object_safe_contracts(
    _: &dyn HostBackend,
    _: &dyn ClientBackend,
    _: &dyn GameStreamRoute,
    _: &dyn VideoSink,
    _: &dyn AudioSink,
    _: &dyn PairingControl,
    _: &dyn PairingSecretStore,
    _: &dyn LeaseGuard,
    _: &dyn RouteResource,
) {
}

#[test]
fn lease_revocation_and_attempt_generation_are_enforced() {
    use std::sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    };
    struct Guard {
        revoked: AtomicBool,
        expected: LeaseDescriptor,
    }
    impl Cancellation for Guard {
        fn cancel(&self) {
            self.revoked.store(true, Ordering::Release);
        }
        fn is_cancelled(&self) -> bool {
            self.revoked.load(Ordering::Acquire)
        }
    }
    impl LeaseGuard for Guard {
        fn validate(&self, descriptor: &LeaseDescriptor) -> MediaResult<()> {
            if !self.is_cancelled() && descriptor == &self.expected {
                return Ok(());
            }
            Err(MediaError {
                code: MediaErrorCode::Unauthorized,
                stage: MediaStage::Authorization,
                detail: "租约已撤销".into(),
                retryable: false,
                upstream_code: None,
            })
        }
    }
    let id = NonZeroU64::new(2).unwrap();
    let descriptor = LeaseDescriptor {
        id: "session-example".into(),
        peer_device_id: "peer-example".into(),
        generation: Generation(id),
    };
    let guard = Arc::new(Guard {
        revoked: AtomicBool::new(false),
        expected: descriptor.clone(),
    });
    let lease = SessionLease::from_authenticated(descriptor, guard.clone()).unwrap();
    let context = MediaContext {
        media_id: MediaSessionId(NonZeroU64::new(11).unwrap()),
        wire_media_id: WireMediaId(NonZeroU64::new(7).unwrap()),
        session_id: "session-example".into(),
        generation: Generation(id),
    };
    let mut message = PairingMessage {
        schema_version: SchemaVersion,
        session_id: context.session_id.clone(),
        media_id: context.wire_media_id,
        generation: context.generation,
        attempt_id: "a1".into(),
        payload: PairingPayload::Armed {},
    };
    message.validate_for(&lease, &context, "a1").unwrap();
    assert!(message.validate_for(&lease, &context, "a2").is_err());
    message.generation = Generation(NonZeroU64::new(1).unwrap());
    assert!(message.validate_for(&lease, &context, "a1").is_err());
    message.generation = context.generation;
    message.payload = PairingPayload::Completed {
        success: false,
        error: None,
    };
    assert!(message.validate_for(&lease, &context, "a1").is_err());
    guard.cancel();
    assert!(context.validate_for(&lease).is_err());
}
