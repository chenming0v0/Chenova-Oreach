// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::fail;
use oreach_media_api::*;
use std::{
    collections::HashSet,
    time::{Duration, Instant},
};

pub(crate) struct Attempt {
    pub key: AttemptKey,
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
        cancellation: std::sync::Arc<dyn Cancellation>,
    ) -> MediaResult<()> {
        key.validate()?;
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
            deadline: Instant::now() + Duration::from_secs(30),
            cancellation,
        });
        Ok(())
    }
}
