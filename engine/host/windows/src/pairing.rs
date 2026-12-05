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
pub(crate) struct Completion {
    pub attempt_id: String,
    pub submitted: bool,
    pub result: MediaResult<()>,
}
#[derive(Default)]
pub(crate) struct Pairing {
    pub current: Option<Attempt>,
    used: HashSet<String>,
    completed: Option<(AttemptKey, MediaResult<()>)>,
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
    pub fn completed_result(&self, pin: &PairingPin) -> Option<MediaResult<()>> {
        let (key, result) = self.completed.as_ref()?;
        (pin.media_id == key.media_id
            && pin.generation == key.generation
            && pin.attempt_id == key.attempt_id)
            .then(|| result.clone())
    }

    pub fn prompt_ready(
        &self,
        prompts: u64,
        client: Option<&str>,
        now: Instant,
    ) -> MediaResult<bool> {
        let Some(attempt) = &self.current else {
            return Ok(false);
        };
        if attempt.cancellation.is_cancelled() {
            return Err(crate::error::cancelled());
        }
        if now >= attempt.deadline {
            return Err(fail(
                MediaErrorCode::Timeout,
                MediaStage::Pairing,
                "自动连接握手超时",
            ));
        }
        if prompts > attempt.prompt_before + 1 {
            return Err(fail(
                MediaErrorCode::PairingAmbiguous,
                MediaStage::Pairing,
                "同时出现多个握手提示",
            ));
        }
        if prompts == attempt.prompt_before + 1 {
            if client != Some(attempt.request.client_unique_id.as_str()) {
                return Err(fail(
                    MediaErrorCode::PairingAmbiguous,
                    MediaStage::Pairing,
                    "上游握手客户端不属于当前会话",
                ));
            }
            return Ok(!attempt.submitted);
        }
        Ok(false)
    }

    pub fn complete(
        &mut self,
        lease: &SessionLease,
        context: &MediaContext,
        message: &PairingMessage,
    ) -> MediaResult<Completion> {
        let attempt = self.current.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "没有当前握手",
            )
        })?;
        message.validate_for(lease, context, &attempt.key.attempt_id)?;
        let PairingPayload::Completed { success, error } = &message.payload else {
            return Err(fail(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "要求握手完成消息",
            ));
        };
        if attempt.cancellation.is_cancelled() {
            return Err(crate::error::cancelled());
        }
        // 客户端已通过固定证书验证已有身份时，上游不会再次请求 PIN。
        // 仅接收当前已授权会话的完成结果，同时移除本轮超时计时器。
        let result = if *success {
            Ok(())
        } else {
            Err(error.clone().unwrap())
        };
        let attempt = self.current.take().unwrap();
        self.completed = Some((attempt.key.clone(), result.clone()));
        Ok(Completion {
            attempt_id: attempt.key.attempt_id,
            submitted: attempt.submitted,
            result,
        })
    }
}

#[cfg(test)]
#[path = "pairing_tests.rs"]
mod tests;
