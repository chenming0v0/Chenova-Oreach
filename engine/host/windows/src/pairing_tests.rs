use super::*;
use std::{
    num::NonZeroU64,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
};
struct Cancel(AtomicBool);
impl Cancellation for Cancel {
    fn cancel(&self) {
        self.0.store(true, Ordering::Release);
    }
    fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
}
fn key(id: &str) -> AttemptKey {
    AttemptKey {
        media_id: MediaSessionId(NonZeroU64::new(1).unwrap()),
        generation: Generation(NonZeroU64::new(1).unwrap()),
        attempt_id: id.into(),
    }
}
fn prepare() -> PairPrepare {
    PairPrepare {
        client_unique_id: "unique-client".into(),
        client_name: "cloud".into(),
        pin: SecretPin::new("3195".into()).unwrap(),
    }
}
fn pin(key: &AttemptKey) -> PairingPin {
    PairingPin {
        schema_version: SchemaVersion,
        media_id: key.media_id,
        generation: key.generation,
        attempt_id: key.attempt_id.clone(),
        pin: SecretPin::new("3195".into()).unwrap(),
    }
}
#[test]
fn arm_is_immediate_and_rejects_stale_or_duplicate_pin() {
    let mut state = Pairing::default();
    let cancellation = Arc::new(Cancel(AtomicBool::new(false)));
    let current = key("current");
    state
        .arm(current.clone(), prepare(), 0, cancellation.clone())
        .unwrap();
    assert!(state.check_pin(&pin(&current)).is_ok());
    assert_eq!(
        state.check_pin(&pin(&key("old"))).err().unwrap().code,
        MediaErrorCode::StaleGeneration
    );
    let mut wrong = pin(&current);
    wrong.pin = SecretPin::new("0000".into()).unwrap();
    assert_eq!(
        state.check_pin(&wrong).err().unwrap().code,
        MediaErrorCode::InvalidInput
    );
    state.current.as_mut().unwrap().submitted = true;
    assert_eq!(
        state.check_pin(&pin(&current)).err().unwrap().code,
        MediaErrorCode::InvalidState
    );
    state.current.take();
    assert_eq!(
        state
            .arm(current, prepare(), 0, cancellation.clone())
            .unwrap_err()
            .code,
        MediaErrorCode::StaleGeneration
    );
    state.arm(key("next"), prepare(), 0, cancellation).unwrap();
}

impl LeaseGuard for Cancel {
    fn validate(&self, _: &LeaseDescriptor) -> MediaResult<()> {
        if self.is_cancelled() {
            Err(crate::error::cancelled())
        } else {
            Ok(())
        }
    }
}
fn fixture() -> (
    Pairing,
    Arc<Cancel>,
    SessionLease,
    MediaContext,
    PairingMessage,
) {
    let cancellation = Arc::new(Cancel(AtomicBool::new(false)));
    let ctx = MediaContext {
        media_id: key("current").media_id,
        wire_media_id: WireMediaId(NonZeroU64::new(2).unwrap()),
        session_id: "reconnect-session".into(),
        generation: key("current").generation,
    };
    let lease = SessionLease::from_authenticated(
        LeaseDescriptor {
            id: ctx.session_id.clone(),
            peer_device_id: "authenticated-phone".into(),
            generation: ctx.generation,
        },
        cancellation.clone(),
    )
    .unwrap();
    let message = PairingMessage {
        schema_version: SchemaVersion,
        session_id: ctx.session_id.clone(),
        media_id: ctx.wire_media_id,
        generation: ctx.generation,
        attempt_id: "current".into(),
        payload: PairingPayload::Completed {
            success: true,
            error: None,
        },
    };
    let mut pairing = Pairing::default();
    pairing
        .arm(key("current"), prepare(), 0, cancellation.clone())
        .unwrap();
    (pairing, cancellation, lease, ctx, message)
}

#[test]
fn cached_connection_completes_without_prompt_and_has_no_late_timeout() {
    let (mut pairing, _, lease, ctx, message) = fixture();
    let deadline = pairing.current.as_ref().unwrap().deadline;
    assert!(!pairing
        .prompt_ready(0, None, deadline - Duration::from_secs(25))
        .unwrap());
    let completed = pairing.complete(&lease, &ctx, &message).unwrap();
    assert!(completed.result.is_ok());
    assert!(!completed.submitted);
    assert!(pairing.current.is_none());
    assert!(!pairing
        .prompt_ready(0, None, deadline + Duration::from_secs(120))
        .unwrap());
    assert!(pairing
        .completed_result(&pin(&key("current")))
        .unwrap()
        .is_ok());
    assert!(pairing.completed_result(&pin(&key("old"))).is_none());
}

#[test]
fn first_connection_waits_without_blocking_then_submits_only_its_prompt() {
    let (mut pairing, _, lease, ctx, message) = fixture();
    let now = Instant::now();
    for _ in 0..100 {
        assert!(!pairing.prompt_ready(0, None, now).unwrap());
    }
    assert!(pairing.prompt_ready(1, Some("unique-client"), now).unwrap());
    pairing.current.as_mut().unwrap().submitted = true;
    assert!(!pairing.prompt_ready(1, Some("unique-client"), now).unwrap());
    assert!(pairing.complete(&lease, &ctx, &message).unwrap().submitted);
    assert!(pairing.current.is_none());
}

#[test]
fn wrong_client_and_multiple_prompts_are_rejected() {
    let (pairing, _, _, _, _) = fixture();
    for (count, client) in [
        (1, Some("another-client")),
        (1, None),
        (2, Some("unique-client")),
    ] {
        assert_eq!(
            pairing
                .prompt_ready(count, client, Instant::now())
                .unwrap_err()
                .code,
            MediaErrorCode::PairingAmbiguous
        );
    }
}

#[test]
fn failures_before_a_prompt_clear_wait_and_retain_the_actual_error() {
    let (mut pairing, _, lease, ctx, mut message) = fixture();
    let error = fail(
        MediaErrorCode::TransportClosed,
        MediaStage::Pairing,
        "连接中断",
    );
    message.payload = PairingPayload::Completed {
        success: false,
        error: Some(error.clone()),
    };
    let completed = pairing.complete(&lease, &ctx, &message).unwrap();
    assert_eq!(completed.result.unwrap_err().code, error.code);
    assert!(pairing.current.is_none());
    assert_eq!(
        pairing
            .completed_result(&pin(&key("current")))
            .unwrap()
            .unwrap_err()
            .code,
        error.code
    );
}

#[test]
fn stale_completion_never_clears_the_current_wait() {
    for field in ["attempt", "session", "generation", "media"] {
        let (mut pairing, _, lease, ctx, mut message) = fixture();
        match field {
            "attempt" => message.attempt_id = "old".into(),
            "session" => message.session_id = "old-session".into(),
            "generation" => message.generation = Generation(NonZeroU64::new(2).unwrap()),
            _ => message.media_id = WireMediaId(NonZeroU64::new(3).unwrap()),
        }
        assert!(pairing.complete(&lease, &ctx, &message).is_err());
        assert!(pairing.current.is_some());
        assert!(pairing.completed_result(&pin(&key("current"))).is_none());
    }
}

#[test]
fn cancellation_and_unfinished_deadline_remain_effective() {
    let (pairing, cancellation, _, _, _) = fixture();
    assert_eq!(
        pairing
            .prompt_ready(0, None, pairing.current.as_ref().unwrap().deadline)
            .unwrap_err()
            .code,
        MediaErrorCode::Timeout
    );
    cancellation.cancel();
    assert_eq!(
        pairing
            .prompt_ready(0, None, Instant::now())
            .unwrap_err()
            .code,
        MediaErrorCode::Cancelled
    );
    let (mut pairing, cancellation, lease, ctx, message) = fixture();
    cancellation.cancel();
    assert!(pairing.complete(&lease, &ctx, &message).is_err());
    assert!(pairing.current.is_some());
}
