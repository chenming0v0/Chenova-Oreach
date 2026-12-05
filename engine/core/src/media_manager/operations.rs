// SPDX-License-Identifier: AGPL-3.0-only
use super::PlatformHold;
use super::{
    cancellation::Signal,
    failure,
    state::{Auth, MediaManager, RunState, Running, StartSpec, CLIENT_BUSY},
};
use oreach_media_api::*;
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc, Arc, Mutex,
    },
};
impl MediaManager {
    pub(crate) fn begin(
        &self,
        auth: Arc<Auth>,
        spec: StartSpec,
        hold: Option<Box<dyn PlatformHold>>,
    ) -> MediaResult<OperationAccepted> {
        let mut active = self.inner.active.lock().unwrap();
        if self.inner.closed.load(Ordering::Acquire) || active.is_some() {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Request,
                "请先完整停止当前媒体角色",
            ));
        }
        auth.lease.validate()?;
        let role = match &spec {
            StartSpec::Host(_) => MediaRole::Host,
            StartSpec::Client(_) => MediaRole::Client,
        };
        if role != auth.role {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "媒体角色与独立批准不匹配",
            ));
        }
        if role == MediaRole::Client
            && CLIENT_BUSY
                .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
                .is_err()
        {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Request,
                "本进程已有活动客户端",
            ));
        }
        let id = MediaSessionId(super::next_id());
        let operation_id = OperationId(super::next_id());
        let context = MediaContext {
            media_id: id,
            wire_media_id: match &spec {
                StartSpec::Host(_) => WireMediaId(super::next_id()),
                StartSpec::Client(r) => r.offer.media_id,
            },
            session_id: auth.lease.descriptor().id.clone(),
            generation: auth.lease.descriptor().generation,
        };
        let operation = OperationSnapshot {
            operation_id,
            media_id: id,
            generation: context.generation,
            kind: if role == MediaRole::Host {
                OperationKind::HostPrepare
            } else {
                OperationKind::ClientStart
            },
            state: OperationState::Pending,
            error: None,
        };
        let (tx, rx) = mpsc::sync_channel(256);
        let signal = Arc::new(Signal::default());
        let stream = super::stream_state::StreamState::new(
            context.clone(),
            &spec,
            signal.clone(),
            operation_id,
        );
        auth.features.lock().unwrap().context = Some(context.clone());
        let run = Arc::new(Running {
            owner: Arc::downgrade(&self.inner),
            context: context.clone(),
            role,
            auth,
            adapters: self.inner.adapters.lock().unwrap().clone(),
            stream_adapters: self.inner.stream_adapters.lock().unwrap().clone(),
            stream_route_validation: self.inner.stream_route_validation.lock().unwrap().clone(),
            signal,
            stop_epoch: AtomicU64::new(0),
            callback_tx: tx,
            overflow: AtomicBool::new(false),
            terminal: Mutex::new(None),
            stream_terminal: Mutex::new(None),
            worker: Mutex::new(None),
            io_gate: Mutex::new(()),
            state: Mutex::new(RunState {
                stream,
                snapshot: MediaSnapshot {
                    schema_version: SchemaVersion,
                    context: context.clone(),
                    role,
                    phase: if role == MediaRole::Host {
                        MediaPhase::PreparingHost
                    } else {
                        MediaPhase::Negotiating
                    },
                    last_seq: 0,
                    operation: operation.clone(),
                    route: None,
                    selected_app: None,
                    display: match &spec {
                        StartSpec::Client(request) => Some(request.offer.display.clone()),
                        StartSpec::Host(_) => None,
                    },
                    statistics: super::events::empty_statistics(),
                    error: None,
                },
                operations: HashMap::from([(operation_id, operation)]),
                route: None,
                hold,
                stop: None,
                attempt: None,
                last_presented: None,
                last_decoded: None,
                backend_stopped: false,
                route_closed: false,
            }),
        });
        self.inner.sessions.lock().unwrap().insert(id, run.clone());
        *active = Some(id);
        let work = run.clone();
        match std::thread::Builder::new()
            .name("oreach-media-manager".into())
            .spawn(move || super::worker::run(work, spec, rx))
        {
            Ok(join) => *run.worker.lock().unwrap() = Some(join),
            Err(_) => {
                self.inner.sessions.lock().unwrap().remove(&id);
                *active = None;
                if role == MediaRole::Client {
                    CLIENT_BUSY.store(false, Ordering::Release);
                }
                return Err(failure(
                    MediaErrorCode::Io,
                    MediaStage::Request,
                    "无法创建媒体管理线程",
                ));
            }
        }
        Ok(OperationAccepted {
            schema_version: SchemaVersion,
            operation_id,
            media_id: id,
            generation: context.generation,
        })
    }
}
impl Running {
    pub fn operation(&self, kind: OperationKind) -> OperationSnapshot {
        let op = OperationSnapshot {
            operation_id: OperationId(super::next_id()),
            media_id: self.context.media_id,
            generation: self.context.generation,
            kind,
            state: OperationState::Pending,
            error: None,
        };
        let mut state = self.state.lock().unwrap();
        state.operations.insert(op.operation_id, op.clone());
        state.snapshot.operation = op.clone();
        op
    }
    pub fn request_stop(&self, reason: StopReason) -> MediaResult<OperationAccepted> {
        let id = {
            let mut state = self.state.lock().unwrap();
            if let Some((id, _)) = state.stop {
                if state.operations[&id].state == OperationState::Pending
                    || state.snapshot.phase == MediaPhase::Closed
                {
                    return Ok(OperationAccepted {
                        schema_version: SchemaVersion,
                        operation_id: id,
                        media_id: self.context.media_id,
                        generation: self.context.generation,
                    });
                }
            }
            if state.snapshot.phase == MediaPhase::Closed {
                return Ok(OperationAccepted {
                    schema_version: SchemaVersion,
                    operation_id: state.snapshot.operation.operation_id,
                    media_id: self.context.media_id,
                    generation: self.context.generation,
                });
            }
            let id = OperationId(super::next_id());
            let op = OperationSnapshot {
                operation_id: id,
                media_id: self.context.media_id,
                generation: self.context.generation,
                kind: OperationKind::Stop,
                state: OperationState::Pending,
                error: None,
            };
            state.operations.insert(id, op.clone());
            state.snapshot.operation = op;
            session_log::record("engine", "media.stop_requested", &format!(
                "media_id={} generation={} role={:?} reason={:?} prior_phase={:?} frames={} error_code={:?} error_stage={:?} upstream_code={:?}",
                self.context.media_id.0, self.context.generation.0, self.role, reason, state.snapshot.phase,
                state.snapshot.statistics.frames_presented, state.snapshot.error.as_ref().map(|e| e.code),
                state.snapshot.error.as_ref().map(|e| e.stage), state.snapshot.error.as_ref().and_then(|e| e.upstream_code)), true);
            state.stop = Some((id, reason));
            state.snapshot.phase = MediaPhase::Stopping;
            state.stream.stop();
            self.stop_epoch.fetch_add(1, Ordering::Release);
            id
        };
        // 回调只入队，此入口由请求/管理线程调用；interrupt不等待start持有的锁。
        if self.role == MediaRole::Client {
            let _input = self.io_gate.lock().unwrap();
            if let Some(client) = &self.adapters.client {
                let _ = client.input(&InputBatchRequest {
                    schema_version: SchemaVersion,
                    media_id: self.context.media_id,
                    generation: self.context.generation,
                    events: vec![InputEvent::ReleaseAll {}],
                });
            }
        }
        let attempt = {
            let mut state = self.state.lock().unwrap();
            state
                .attempt
                .as_mut()
                .filter(|attempt| !attempt.finished)
                .map(|attempt| {
                    attempt.finished = true;
                    attempt.pin = None;
                    attempt.wake.notify_waiters();
                    AttemptKey {
                        media_id: self.context.media_id,
                        generation: self.context.generation,
                        attempt_id: attempt.id.clone(),
                    }
                })
        };
        if self.role == MediaRole::Host {
            if let (Some(attempt), Some(host)) = (attempt, self.adapters.host.as_ref()) {
                let _ = host.cancel_pairing(&attempt);
            }
        }
        self.signal.cancel();
        self.auth.guard.cancel();
        self.auth.wire.cancel();
        let route = self.state.lock().unwrap().route.clone();
        if let Some(route) = route {
            route.cancel();
        }
        if let Some(client) = &self.adapters.client {
            if self.role == MediaRole::Client {
                client.interrupt(&self.context);
            }
        }
        if let Some(host) = &self.adapters.host {
            if self.role == MediaRole::Host {
                host.interrupt(&self.context);
            }
        }
        Ok(OperationAccepted {
            schema_version: SchemaVersion,
            operation_id: id,
            media_id: self.context.media_id,
            generation: self.context.generation,
        })
    }
    pub fn finish_slot(&self) {
        if self.role == MediaRole::Client {
            CLIENT_BUSY.store(false, Ordering::Release);
        }
        if let Some(owner) = self.owner.upgrade() {
            let mut active = owner.active.lock().unwrap();
            if *active == Some(self.context.media_id) {
                *active = None;
            }
        }
    }
}
