// SPDX-License-Identifier: AGPL-3.0-only
use super::{binding::Binding, error, failure};
use crate::{
    assembly::{MediaAuthorizationPhase, MediaAuthorizationView},
    EngineError,
};
use oreach_core::media::MediaConnectCancel;
use oreach_media_api::*;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Condvar, Mutex,
};
use std::{thread::JoinHandle, time::Duration};

pub(super) struct Job {
    pub binding: Binding,
    pub lease: Arc<SessionLease>,
    pub view: Mutex<MediaAuthorizationView>,
    pub start: Mutex<Option<OperationAccepted>>,
    pub context: Mutex<Option<MediaContext>>,
    pub worker: Mutex<Option<JoinHandle<()>>>,
    pub released: AtomicBool,
    cancelled: Mutex<bool>,
    wake: Condvar,
    cancel: Option<MediaConnectCancel>,
}
impl Job {
    pub fn new(
        id: u64,
        binding: Binding,
        lease: Arc<SessionLease>,
        cancel: Option<MediaConnectCancel>,
    ) -> Arc<Self> {
        Arc::new(Self {
            view: Mutex::new(MediaAuthorizationView {
                authorization_id: id,
                role: binding.expected.role,
                phase: MediaAuthorizationPhase::Preparing,
                invitation: None,
                session_id: Some(binding.expected.session_id.clone()),
                peer_device_id: Some(binding.expected.peer_device_id.clone()),
                generation: binding.expected.generation,
                packet_size: 0,
                failure: None,
            }),
            binding,
            lease,
            cancel,
            start: Mutex::new(None),
            context: Mutex::new(None),
            worker: Mutex::new(None),
            released: AtomicBool::new(false),
            cancelled: Mutex::new(false),
            wake: Condvar::new(),
        })
    }
    pub fn check(&self) -> Result<(), EngineError> {
        if self.is_cancelled() || self.released.load(Ordering::Acquire) {
            return Err(error(MediaErrorCode::Cancelled, "Android媒体会话已取消"));
        }
        self.binding.lease(&self.lease)
    }
    pub fn check_media(&self) -> MediaResult<()> {
        self.check()
            .map_err(|_| failure(MediaErrorCode::Unauthorized, "Android媒体授权已撤销"))
    }
    pub fn bind_context(
        &self,
        context: &MediaContext,
        lease: &Arc<SessionLease>,
    ) -> MediaResult<()> {
        self.check_media()?;
        context.validate_for(lease)?;
        if !Arc::ptr_eq(lease, &self.lease) {
            return Err(failure(MediaErrorCode::Unauthorized, "媒体不属于同一lease"));
        }
        let mut slot = self.context.lock().unwrap();
        if slot.as_ref().is_some_and(|old| old != context) {
            return Err(failure(MediaErrorCode::Busy, "授权已被另一媒体操作消费"));
        }
        *slot = Some(context.clone());
        Ok(())
    }
    pub fn pause(&self, duration: Duration) -> Result<(), EngineError> {
        let cancelled = self.cancelled.lock().unwrap();
        drop(
            self.wake
                .wait_timeout_while(cancelled, duration, |v| !*v)
                .unwrap(),
        );
        self.check()
    }
}
impl Cancellation for Job {
    fn cancel(&self) {
        *self.cancelled.lock().unwrap() = true;
        self.wake.notify_all();
        self.binding.cancel();
        if let Some(cancel) = &self.cancel {
            cancel.cancel();
        }
    }
    fn is_cancelled(&self) -> bool {
        *self.cancelled.lock().unwrap()
    }
}
