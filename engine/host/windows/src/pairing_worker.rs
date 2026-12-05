// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::{cancelled, fail},
    worker::{Reply, Worker},
};
use oreach_media_api::*;
use std::{sync::Arc, time::Instant};

pub(super) struct PendingPin {
    lease: Arc<SessionLease>,
    request: PairingPin,
    operation: OperationContext,
    reply: Reply<()>,
}

impl Worker {
    pub(super) fn arm(
        &mut self,
        lease: Arc<SessionLease>,
        attempt: AttemptKey,
        request: PairPrepare,
        operation: OperationContext,
    ) -> MediaResult<()> {
        self.authorize(&lease)?;
        self.check(&lease, Some(&operation), true)?;
        let mut control = self.shared.control.lock().unwrap();
        if control.ready.is_none() || control.restart || control.stop {
            return Err(fail(
                MediaErrorCode::Busy,
                MediaStage::Pairing,
                "host 正在恢复或停止",
            ));
        }
        let route = control.route.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Route,
                "配对前必须绑定已授权 host route",
            )
        })?;
        route.validate()?;
        let session = self.session.as_mut().unwrap();
        if attempt.media_id != session.request.context.media_id
            || attempt.generation != session.request.context.generation
        {
            return Err(fail(
                MediaErrorCode::StaleGeneration,
                MediaStage::Pairing,
                "attempt 不属于当前 host",
            ));
        }
        let prompts = session.process.observation.lock().unwrap().prompts;
        // 每轮只允许一个提示；成功重试也需要新的受控进程，不能消费残留提示。
        if prompts != 0 {
            return Err(fail(
                MediaErrorCode::PairingAmbiguous,
                MediaStage::Pairing,
                "配对前出现未关联 PIN 提示，请停止并重新准备 host",
            ));
        }
        session
            .pairing
            .arm(attempt.clone(), request, prompts, operation.cancellation)?;
        control.attempt = Some(attempt);
        Ok(())
    }
    pub(super) fn begin_pin(
        &mut self,
        lease: Arc<SessionLease>,
        request: PairingPin,
        operation: OperationContext,
        reply: Reply<()>,
    ) {
        let validation = self
            .authorize(&lease)
            .and_then(|_| self.check(&lease, Some(&operation), true))
            .and_then(|_| request.validate());
        if let Err(error) = validation {
            let _ = reply.send(Err(error));
            return;
        }
        let pairing = &self.session.as_ref().unwrap().pairing;
        // 远端已确认复用身份时，迟到的提交命令只接收已有结果，不再等待提示。
        if let Some(result) = pairing.completed_result(&request) {
            let _ = reply.send(result);
            return;
        }
        if let Err(error) = pairing.check_pin(&request) {
            let _ = reply.send(Err(error));
            return;
        }
        if self.pending_pin.is_some() {
            let _ = reply.send(Err(fail(
                MediaErrorCode::Busy,
                MediaStage::Pairing,
                "握手提交已在处理",
            )));
            return;
        }
        self.pending_pin = Some(PendingPin {
            lease,
            request,
            operation,
            reply,
        });
    }

    pub(super) fn finish_pending_pin(&mut self, result: MediaResult<()>) {
        if let Some(pending) = self.pending_pin.take() {
            let _ = pending.reply.send(result);
        }
    }

    pub(super) fn poll_pin(&mut self) {
        let Some(pending) = self.pending_pin.take() else {
            return;
        };
        match self.try_pin(&pending.lease, &pending.request, &pending.operation) {
            Ok(false) => self.pending_pin = Some(pending),
            result => {
                if result.as_ref().err().is_some_and(|error| {
                    matches!(
                        error.code,
                        MediaErrorCode::Cancelled
                            | MediaErrorCode::Timeout
                            | MediaErrorCode::Io
                            | MediaErrorCode::Unauthorized
                            | MediaErrorCode::TransportClosed
                            | MediaErrorCode::PairingAmbiguous
                    )
                }) {
                    self.shared.control.lock().unwrap().restart = true;
                }
                let _ = pending.reply.send(result.map(|_| ()));
            }
        }
    }

    fn try_pin(
        &mut self,
        lease: &SessionLease,
        request: &PairingPin,
        operation: &OperationContext,
    ) -> MediaResult<bool> {
        self.authorize(lease)?;
        self.check(lease, Some(operation), true)?;
        let session = self.session.as_ref().unwrap();
        session.process.alive()?;
        session.pairing.check_pin(request)?;
        let ready = {
            let seen = session.process.observation.lock().unwrap();
            session.pairing.prompt_ready(
                seen.prompts,
                seen.pending_client.as_deref(),
                Instant::now(),
            )?
        };
        if !ready {
            // 立即归还工作线程，让 completed、stop 和 shutdown 可以继续执行。
            return Ok(false);
        }
        let control = self.shared.control.lock().unwrap();
        if control.stop || control.restart || operation.cancellation.is_cancelled() {
            return Err(cancelled());
        }
        lease.validate()?;
        session.request.lease.validate()?;
        control.route.as_ref().ok_or_else(cancelled)?.validate()?;
        let session = self.session.as_mut().unwrap();
        session.process.submit(&request.pin)?;
        session.pairing.current.as_mut().unwrap().submitted = true;
        drop(control);
        self.emit(BackendEvent::PairingSubmitted {
            attempt_id: request.attempt_id.clone(),
        });
        Ok(true)
    }

    pub(super) fn completed(
        &mut self,
        lease: &SessionLease,
        message: PairingMessage,
    ) -> MediaResult<()> {
        self.authorize(lease)?;
        self.check(lease, None, true)?;
        let session = self.session.as_mut().unwrap();
        let completion = session
            .pairing
            .complete(lease, &session.request.context, &message)?;
        session_log::record(
            "host",
            "host.handshake_completed",
            &format!(
                "media_id={} generation={} success={} pin_submitted={} cached_identity={}",
                session.request.context.media_id.0,
                session.request.context.generation.0,
                completion.result.is_ok(),
                completion.submitted,
                completion.result.is_ok() && !completion.submitted
            ),
            true,
        );
        {
            let mut control = self.shared.control.lock().unwrap();
            control.attempt = None;
            if completion.result.is_err() {
                control.restart = true;
                control.ready = None;
            }
        }
        self.finish_pending_pin(completion.result.clone());
        self.emit(BackendEvent::PairingVerified {
            attempt_id: completion.attempt_id,
            result: completion.result,
        });
        Ok(())
    }
}
