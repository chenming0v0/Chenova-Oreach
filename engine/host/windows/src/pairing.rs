// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::fail;
use oreach_media_api::*;
use std::{
    collections::HashSet,
    time::{Duration, Instant},
};

pub(crate) struct Attempt {
    pub key: AttemptKey,
    pub request: PairPrepare,
    pub prompt_before: u64,
    pub submitted: bool,
    pub deadline: Instant,
    pub cancellation: std::sync::Arc<dyn Cancellation>,
}
#[derive(Default)]
pub(crate) struct Pairing {
    pub current: Option<Attempt>,
    used: HashSet<String>,
}
impl Pairing {
    pub fn arm(
        &mut self,
        key: AttemptKey,
        request: PairPrepare,
        prompts: u64,
        cancellation: std::sync::Arc<dyn Cancellation>,
    ) -> MediaResult<()> {
        key.validate()?;
        request.validate()?;
        if self.current.is_some() {
            return Err(fail(
                MediaErrorCode::Busy,
                MediaStage::Pairing,
                "已有待完成配对",
            ));
        }
        if !self.used.insert(key.attempt_id.clone()) {
            return Err(fail(
                MediaErrorCode::StaleGeneration,
                MediaStage::Pairing,
                "attempt_id 已使用，重试必须生成新 ID",
            ));
        }
        self.current = Some(Attempt {
            key,
            request,
            prompt_before: prompts,
            submitted: false,
            deadline: Instant::now() + Duration::from_secs(30),
            cancellation,
        });
        Ok(())
    }
    pub fn check_pin(&self, pin: &PairingPin) -> MediaResult<&Attempt> {
        pin.validate()?;
        let current = self.current.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "没有已 armed 的配对",
            )
        })?;
        if pin.media_id != current.key.media_id
            || pin.generation != current.key.generation
            || pin.attempt_id != current.key.attempt_id
        {
            return Err(fail(
                MediaErrorCode::StaleGeneration,
                MediaStage::Pairing,
                "PIN 不属于当前 attempt",
            ));
        }
        if pin.pin != current.request.pin {
            return Err(fail(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "PIN 与已批准的 pair.prepare 不一致",
            ));
        }
        if current.submitted {
            return Err(fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "本次 PIN 已提交",
            ));
        }
        Ok(current)
    }
}

#[cfg(test)]
mod tests {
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
}
