// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::{Inner, Running},
};
use oreach_media_api::*;
use std::{
    collections::VecDeque,
    sync::{Arc, Weak},
    time::Duration,
};
use tokio::sync::Notify;
pub(crate) struct Attempt {
    pub id: String,
    pub operation: OperationId,
    pub pin: Option<SecretPin>,
    pub armed: bool,
    pub finished: bool,
    pub receiving: bool,
    pub mailbox: VecDeque<PairingMessage>,
    pub wake: Arc<Notify>,
}
pub(crate) struct Control {
    pub owner: Weak<Inner>,
}
impl Control {
    fn current(
        &self,
        lease: &Arc<SessionLease>,
        message: &PairingMessage,
    ) -> MediaResult<Arc<Running>> {
        let owner = self.owner.upgrade().ok_or_else(stale)?;
        let id = owner.active.lock().unwrap().ok_or_else(stale)?;
        let run = owner
            .sessions
            .lock()
            .unwrap()
            .get(&id)
            .cloned()
            .ok_or_else(stale)?;
        if !Arc::ptr_eq(lease, &run.auth.lease) {
            return Err(stale());
        }
        message.validate_for(lease, &run.context, &message.attempt_id)?;
        if run.signal.is_cancelled() {
            return Err(stale());
        }
        Ok(run)
    }
}
impl PairingControl for Control {
    fn send(&self, lease: Arc<SessionLease>, message: PairingMessage) -> MediaFuture<'_, ()> {
        Box::pin(async move {
            let run = self.current(&lease, &message)?;
            if run.role != MediaRole::Client {
                return Err(stale());
            }
            if let PairingPayload::Prepare { request } = &message.payload {
                request.validate()?;
                let mut s = run.state.lock().unwrap();
                if s.attempt.is_some() {
                    return Err(failure(
                        MediaErrorCode::Busy,
                        MediaStage::Pairing,
                        "此会话已经使用配对attempt",
                    ));
                }
                let operation = s.snapshot.operation.operation_id;
                s.attempt = Some(Attempt {
                    id: message.attempt_id.clone(),
                    operation,
                    pin: None,
                    armed: false,
                    finished: false,
                    receiving: false,
                    mailbox: VecDeque::new(),
                    wake: Arc::new(Notify::new()),
                });
            } else {
                let mut s = run.state.lock().unwrap();
                let a = s.attempt.as_mut().ok_or_else(stale)?;
                if a.id != message.attempt_id || a.finished {
                    return Err(stale());
                }
                match &message.payload {
                    PairingPayload::Completed { .. } if a.armed => a.finished = true,
                    PairingPayload::Cancel { .. } => a.finished = true,
                    _ => return Err(stale()),
                }
            }
            let wire = run.auth.wire.clone();
            let sent = message.clone();
            tokio::task::spawn_blocking(move || wire.send(&sent))
                .await
                .map_err(|_| stale())??;
            if let PairingPayload::Completed { success, error } = message.payload {
                run.publish(MediaEventKind::PairingCompleted {
                    attempt_id: message.attempt_id,
                    success,
                    error,
                });
            }
            Ok(())
        })
    }
    fn recv(
        &self,
        lease: Arc<SessionLease>,
        context: MediaContext,
        attempt_id: String,
        cancellation: Arc<dyn Cancellation>,
    ) -> MediaFuture<'_, PairingMessage> {
        Box::pin(async move {
            let probe = PairingMessage {
                schema_version: SchemaVersion,
                session_id: context.session_id.clone(),
                media_id: context.wire_media_id,
                generation: context.generation,
                attempt_id: attempt_id.clone(),
                payload: PairingPayload::Armed {},
            };
            let run = self.current(&lease, &probe)?;
            if run.context != context {
                return Err(stale());
            }
            let wake = {
                let mut s = run.state.lock().unwrap();
                let a = s.attempt.as_mut().ok_or_else(stale)?;
                if a.id != attempt_id || a.receiving || a.finished {
                    return Err(stale());
                }
                a.receiving = true;
                a.wake.clone()
            };
            struct Reading(Arc<Running>);
            impl Drop for Reading {
                fn drop(&mut self) {
                    if let Some(a) = self.0.state.lock().unwrap().attempt.as_mut() {
                        a.receiving = false;
                    }
                }
            }
            let _reading = Reading(run.clone());
            loop {
                lease.validate()?;
                if cancellation.is_cancelled() || run.signal.is_cancelled() {
                    return Err(failure(
                        MediaErrorCode::PairingCancelled,
                        MediaStage::Pairing,
                        "配对等待已取消",
                    ));
                }
                let notified = wake.notified();
                tokio::pin!(notified);
                notified.as_mut().enable();
                {
                    let mut s = run.state.lock().unwrap();
                    let a = s.attempt.as_mut().ok_or_else(stale)?;
                    if let Some(message) = a.mailbox.pop_front() {
                        return Ok(message);
                    }
                }
                tokio::select! { _=notified=>{}, _=run.signal.wait()=>{}, _=tokio::time::sleep(Duration::from_millis(10))=>{} }
            }
        })
    }
}
pub(crate) async fn incoming(run: Arc<Running>, message: PairingMessage) -> MediaResult<()> {
    message.validate_for(&run.auth.lease, &run.context, &message.attempt_id)?;
    if run.signal.is_cancelled() {
        return Err(stale());
    }
    if run.role == MediaRole::Client {
        let mut s = run.state.lock().unwrap();
        let a = s.attempt.as_mut().ok_or_else(stale)?;
        if a.id != message.attempt_id
            || a.finished
            || a.armed
            || !matches!(
                message.payload,
                PairingPayload::Armed {} | PairingPayload::Cancel { .. }
            )
        {
            return Err(stale());
        }
        a.armed = matches!(message.payload, PairingPayload::Armed {});
        if a.mailbox.len() >= 2 {
            return Err(failure(
                MediaErrorCode::QueueFull,
                MediaStage::Pairing,
                "配对邮箱已满",
            ));
        }
        a.mailbox.push_back(message);
        a.wake.notify_one();
        return Ok(());
    }
    match message.payload.clone() {
        PairingPayload::Prepare { request } => {
            let op = run.operation(OperationKind::Pair);
            {
                let mut s = run.state.lock().unwrap();
                if s.attempt.is_some() || s.route.is_none() {
                    return Err(stale());
                }
                s.attempt = Some(Attempt {
                    id: message.attempt_id.clone(),
                    operation: op.operation_id,
                    pin: Some(request.pin.clone()),
                    armed: false,
                    finished: false,
                    receiving: false,
                    mailbox: VecDeque::new(),
                    wake: Arc::new(Notify::new()),
                });
            }
            let key = AttemptKey {
                media_id: run.context.media_id,
                generation: run.context.generation,
                attempt_id: message.attempt_id.clone(),
            };
            let host = run.adapters.host.as_ref().ok_or_else(stale)?;
            let operation = OperationContext {
                operation_id: op.operation_id,
                cancellation: run.signal.clone(),
                events: run.clone(),
            };
            run.phase(MediaPhase::Pairing);
            host.arm_pairing(
                run.auth.lease.clone(),
                key.clone(),
                request.clone(),
                operation.clone(),
            )
            .await?;
            run.auth.lease.validate()?;
            if run.signal.is_cancelled() {
                return Err(stale());
            }
            {
                run.state
                    .lock()
                    .unwrap()
                    .attempt
                    .as_mut()
                    .ok_or_else(stale)?
                    .armed = true;
            }
            let armed = PairingMessage {
                payload: PairingPayload::Armed {},
                ..message
            };
            let wire = run.auth.wire.clone();
            tokio::task::spawn_blocking(move || wire.send(&armed))
                .await
                .map_err(|_| stale())??;
            run.publish(MediaEventKind::PairingArmed {
                attempt_id: key.attempt_id.clone(),
            });
            let result = host
                .submit_pairing_pin(
                    run.auth.lease.clone(),
                    PairingPin {
                        schema_version: SchemaVersion,
                        media_id: key.media_id,
                        generation: key.generation,
                        attempt_id: key.attempt_id,
                        pin: request.pin,
                    },
                    operation,
                )
                .await;
            run.complete(op.operation_id, result.clone());
            result
        }
        PairingPayload::Completed { success, error } => {
            {
                let mut s = run.state.lock().unwrap();
                let a = s.attempt.as_mut().ok_or_else(stale)?;
                if a.id != message.attempt_id || !a.armed || a.finished {
                    return Err(stale());
                }
                a.finished = true;
                a.pin = None;
            }
            let hooks = run.adapters.host_hooks.as_ref().ok_or_else(stale)?;
            (hooks.pairing_completed)(run.auth.lease.clone(), message.clone()).await?;
            run.publish(MediaEventKind::PairingCompleted {
                attempt_id: message.attempt_id,
                success,
                error,
            });
            if !success {
                run.request_stop(StopReason::Failed)?;
            }
            Ok(())
        }
        PairingPayload::Cancel { reason } => {
            let key = {
                let mut s = run.state.lock().unwrap();
                let a = s.attempt.as_mut().ok_or_else(stale)?;
                if a.id != message.attempt_id || a.finished {
                    return Err(stale());
                }
                a.finished = true;
                a.pin = None;
                AttemptKey {
                    media_id: run.context.media_id,
                    generation: run.context.generation,
                    attempt_id: a.id.clone(),
                }
            };
            run.adapters
                .host
                .as_ref()
                .ok_or_else(stale)?
                .cancel_pairing(&key)?;
            run.request_stop(reason)?;
            Ok(())
        }
        _ => Err(stale()),
    }
}
fn stale() -> MediaError {
    failure(
        MediaErrorCode::StaleGeneration,
        MediaStage::Pairing,
        "配对会话或attempt已失效",
    )
}
