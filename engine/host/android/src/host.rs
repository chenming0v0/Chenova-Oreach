// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    native::{self, CapturePin},
    worker,
};
use oreach_media_api::{native as abi, *};
use std::{
    mem::size_of,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Condvar, Mutex,
    },
    time::Duration,
};

struct CallbackState {
    current: Mutex<Option<(MediaContext, Arc<dyn BackendEvents>)>>,
}
unsafe extern "C" fn on_event(user: *mut core::ffi::c_void, event: *const abi::Event) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if user.is_null() || event.is_null() {
            return;
        }
        let source = unsafe { &*event };
        if source.abi_version != 1 || source.struct_size as usize != size_of::<abi::Event>() {
            return;
        }
        let owner = unsafe { &*(user as *const CallbackState) };
        let Some((context, events)) = owner.current.lock().unwrap().clone() else {
            return;
        };
        if source.context.media_id != context.media_id.0.get()
            || source.context.wire_media_id != context.wire_media_id.0.get()
            || source.context.generation != context.generation.0.get()
        {
            return;
        }
        let payload = if source.payload.len == 0 {
            &[][..]
        } else {
            if source.payload.data.is_null() || source.payload.len > 65536 {
                return;
            }
            unsafe { std::slice::from_raw_parts(source.payload.data, source.payload.len as usize) }
        };
        let mapped = match source.kind {
            abi::EVENT_HOST_ACTIVE => Some(BackendEvent::HostActive),
            abi::EVENT_PAIRING_SUBMITTED | abi::EVENT_PAIRING_VERIFIED => {
                serde_json::from_slice::<NativeAttemptRequest>(payload)
                    .ok()
                    .map(|request| {
                        if source.kind == abi::EVENT_PAIRING_SUBMITTED {
                            BackendEvent::PairingSubmitted {
                                attempt_id: request.attempt.attempt_id,
                            }
                        } else {
                            BackendEvent::PairingVerified {
                                attempt_id: request.attempt.attempt_id,
                                result: if source.status == 0 {
                                    Ok(())
                                } else {
                                    Err(native::error(
                                        MediaErrorCode::PairingFailed,
                                        MediaStage::Pairing,
                                        "GameStream 密码验证失败",
                                    ))
                                },
                            }
                        }
                    })
            }
            abi::EVENT_ERROR => serde_json::from_slice::<RequestFailure>(payload)
                .ok()
                .map(|p| BackendEvent::Error(p.error)),
            abi::EVENT_STOP_REQUESTED => serde_json::from_slice::<StopReason>(payload)
                .ok()
                .map(BackendEvent::StopRequested),
            abi::EVENT_STATISTICS => serde_json::from_slice::<MediaStatistics>(payload)
                .ok()
                .map(BackendEvent::Statistics),
            _ => None,
        };
        if let Some(event) = mapped {
            events.emit(&context, event);
        }
    }));
}
struct Active {
    context: MediaContext,
    lease: Arc<SessionLease>,
    pin: CapturePin,
    watch: Arc<(Mutex<bool>, Condvar)>,
    watcher: Option<std::thread::JoinHandle<()>>,
}
pub(crate) struct Inner {
    token: u64,
    state_dir: PathBuf,
    handle: AtomicU64,
    pub(crate) control: Mutex<()>,
    pub(crate) streams: Mutex<crate::stream_change::StreamChanges>,
    active: Mutex<Option<Active>>,
    pending: Mutex<Option<(MediaContext, Arc<AtomicBool>)>>,
    callbacks: Box<CallbackState>,
}
impl Inner {
    pub(crate) fn stream_handle(&self, context: &MediaContext) -> MediaResult<u64> {
        let active = self.active.lock().unwrap();
        let state = active.as_ref().ok_or_else(|| {
            native::error(
                MediaErrorCode::InvalidState,
                MediaStage::Negotiation,
                "host未准备",
            )
        })?;
        if &state.context != context {
            return Err(native::error(
                MediaErrorCode::StaleGeneration,
                MediaStage::Negotiation,
                "旧host上下文",
            ));
        }
        state.context.validate_for(&state.lease)?;
        let pending = self.pending.lock().unwrap();
        if pending
            .as_ref()
            .is_some_and(|(_, flag)| flag.load(Ordering::Acquire))
        {
            return Err(native::error(
                MediaErrorCode::Cancelled,
                MediaStage::Negotiation,
                "host已停止",
            ));
        }
        Ok(self.handle.load(Ordering::Acquire))
    }
    fn cancel_context(&self, context: &MediaContext) -> bool {
        let pending = self.pending.lock().unwrap();
        if let Some((current, cancelled)) = pending.as_ref() {
            if current != context {
                return false;
            }
            cancelled.store(true, Ordering::Release);
        }
        self.interrupt();
        true
    }
    fn interrupt(&self) {
        let handle = self.handle.load(Ordering::Acquire);
        if handle != 0 {
            let _ = native::invoke(|e| unsafe {
                abi::oreach_media_android_host_interrupt_v1(handle, e)
            });
        }
    }
    fn close_locked(&self) -> MediaResult<()> {
        let handle = self.handle.load(Ordering::Acquire);
        if handle == 0 {
            self.pending.lock().unwrap().take();
            return Ok(());
        }
        native::invoke(|e| unsafe { abi::oreach_media_android_host_stop_v1(handle, e) })?;
        let watcher = {
            let mut active = self.active.lock().unwrap();
            active.as_mut().and_then(|state| {
                *state.watch.0.lock().unwrap() = true;
                state.watch.1.notify_all();
                state.watcher.take()
            })
        };
        if let Some(watcher) = watcher {
            let _ = watcher.join();
        }
        native::invoke(|e| unsafe { abi::oreach_media_android_host_destroy_v1(handle, e) })?;
        self.handle.store(0, Ordering::Release);
        *self.streams.lock().unwrap() = crate::stream_change::StreamChanges::default();
        self.callbacks.current.lock().unwrap().take();
        self.active.lock().unwrap().take(); // stop/join 完成后才释放 registry pin。
        self.pending.lock().unwrap().take();
        Ok(())
    }
}
impl Drop for Inner {
    fn drop(&mut self) {
        self.interrupt();
        if self.close_locked().is_err() {
            // 回收失败必须保留回调与 pin，不能让仍在运行的原生线程访问已释放对象。
            if let Some(active) = self.active.get_mut().unwrap().take() {
                std::mem::forget(active);
            }
            let callbacks = std::mem::replace(
                &mut self.callbacks,
                Box::new(CallbackState {
                    current: Mutex::new(None),
                }),
            );
            let _ = Box::leak(callbacks);
        }
    }
}

#[derive(Clone)]
pub struct AndroidHostBackend {
    pub(crate) inner: Arc<Inner>,
}
impl AndroidHostBackend {
    /// 保留原平台调用入口，避免两个公开trait的prepare同名导致调用歧义。
    pub fn prepare(
        &self,
        request: HostPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostPrepared> {
        HostBackend::prepare(self, request, operation)
    }

    /// token 必须来自本 Engine 的本地 getter；state_dir 使用应用 filesDir 的私有子目录。
    pub fn new(platform_token: PlatformToken, private_state_dir: PathBuf) -> MediaResult<Self> {
        if !private_state_dir.is_absolute() {
            return Err(native::error(
                MediaErrorCode::InvalidInput,
                MediaStage::HostPrepare,
                "host state 路径必须为绝对路径",
            ));
        }
        Ok(Self {
            inner: Arc::new(Inner {
                token: platform_token.0.get(),
                state_dir: private_state_dir,
                handle: AtomicU64::new(0),
                control: Mutex::new(()),
                streams: Mutex::new(crate::stream_change::StreamChanges::default()),
                active: Mutex::new(None),
                pending: Mutex::new(None),
                callbacks: Box::new(CallbackState {
                    current: Mutex::new(None),
                }),
            }),
        })
    }
    fn watch(
        handle: u64,
        context: MediaContext,
        lease: Arc<SessionLease>,
        operation: OperationContext,
        cancelled: Arc<AtomicBool>,
        watch: Arc<(Mutex<bool>, Condvar)>,
    ) -> std::thread::JoinHandle<()> {
        // 不持有 Inner，避免最后一个 Arc 在监视线程 Drop 时 join 自己。
        // close_locked 先结束并 join 此线程，再 destroy 原生句柄。
        std::thread::spawn(move || loop {
            let guard = watch.0.lock().unwrap();
            if *guard {
                break;
            }
            let (guard, _) = watch
                .1
                .wait_timeout(guard, Duration::from_millis(25))
                .unwrap();
            if *guard {
                break;
            }
            drop(guard);
            if cancelled.load(Ordering::Acquire)
                || operation.cancellation.is_cancelled()
                || lease.validate().is_err()
            {
                let _ = native::invoke(|e| unsafe {
                    abi::oreach_media_android_host_interrupt_v1(handle, e)
                });
                operation
                    .events
                    .emit(&context, BackendEvent::StopRequested(StopReason::Cancelled));
                break;
            }
        })
    }
}
impl HostBackend for AndroidHostBackend {
    fn capabilities(&self) -> RoleCapabilities {
        native::json_output(|out, e| unsafe {
            abi::oreach_media_android_host_capabilities_v1(out, e)
        })
        .unwrap_or_else(|error| RoleCapabilities {
            compiled: true,
            available: false,
            reason: Some(error),
            permissions: vec![],
            max_sessions: 1,
            codecs: vec![],
            displays: vec![],
            input: InputCapabilities {
                relative_mouse: false,
                absolute_mouse: false,
                mouse_buttons: false,
                scroll: false,
                raw_keyboard: false,
                text: false,
                touch: false,
                tap: false,
                drag: false,
                global_back: false,
                global_home: false,
                requires_accessibility: true,
            },
            audio: AudioCapabilities {
                playback: false,
                system_capture: false,
                modes: vec![AudioMode::Muted],
                sample_rates: vec![],
            },
        })
    }
    fn prepare(
        &self,
        request: HostPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostPrepared> {
        if let Err(error) = request.validate() {
            return Box::pin(async move { Err(error) });
        }
        let cancelled = Arc::new(AtomicBool::new(false));
        {
            let mut pending = self.inner.pending.lock().unwrap();
            if pending.is_some() || self.inner.handle.load(Ordering::Acquire) != 0 {
                return Box::pin(async {
                    Err(native::error(
                        MediaErrorCode::Busy,
                        MediaStage::HostPrepare,
                        "Android host 已占用",
                    ))
                });
            }
            *pending = Some((request.context.clone(), cancelled.clone()));
        }
        let inner = self.inner.clone();
        worker::run(move || {
            let _control = inner.control.lock().unwrap();
            let mut owns_handle = false;
            let context = request.context.clone();
            let result = (|| {
                request.validate()?;
                if cancelled.load(Ordering::Acquire) || operation.cancellation.is_cancelled() {
                    return Err(native::error(
                        MediaErrorCode::Cancelled,
                        MediaStage::HostPrepare,
                        "准备操作已取消",
                    ));
                }
                let capture = request.options.capture_id.ok_or_else(|| {
                    native::error(
                        MediaErrorCode::PermissionRequired,
                        MediaStage::Permission,
                        "需要本次录屏 CaptureId",
                    )
                })?;
                let pin = CapturePin::acquire(inner.token, capture)?;
                *inner.callbacks.current.lock().unwrap() =
                    Some((request.context.clone(), operation.events.clone()));
                let events = abi::Events {
                    abi_version: 1,
                    struct_size: size_of::<abi::Events>() as u32,
                    userdata: (&*inner.callbacks as *const CallbackState)
                        .cast_mut()
                        .cast(),
                    on_event: Some(on_event),
                };
                let mut handle = 0;
                native::invoke(|err| unsafe {
                    abi::oreach_media_android_host_create_v1(&events, &mut handle, err)
                })?;
                inner.handle.store(handle, Ordering::Release);
                owns_handle = true;
                let watch = Arc::new((Mutex::new(false), Condvar::new()));
                let watcher = Self::watch(
                    handle,
                    context.clone(),
                    request.lease.clone(),
                    operation.clone(),
                    cancelled.clone(),
                    watch.clone(),
                );
                let binding = pin.binding;
                *inner.active.lock().unwrap() = Some(Active {
                    context: request.context.clone(),
                    lease: request.lease.clone(),
                    pin,
                    watch,
                    watcher: Some(watcher),
                });
                if cancelled.load(Ordering::Acquire) {
                    inner.interrupt();
                    return Err(native::error(
                        MediaErrorCode::Cancelled,
                        MediaStage::HostPrepare,
                        "准备操作已取消",
                    ));
                }
                let value = NativeHostPrepare {
                    schema_version: SchemaVersion,
                    context: request.context,
                    endpoint: request.endpoint,
                    options: request.options,
                    private_state_dir: inner.state_dir.to_string_lossy().into_owned(),
                };
                native::json_call(&value, |j, e| unsafe {
                    abi::oreach_media_android_host_prepare_v1(handle, j, &binding, e)
                })?;
                request.lease.validate()?;
                if cancelled.load(Ordering::Acquire) || operation.cancellation.is_cancelled() {
                    return Err(native::error(
                        MediaErrorCode::Cancelled,
                        MediaStage::HostPrepare,
                        "准备操作已取消",
                    ));
                }
                native::json_output(|out, e| unsafe {
                    abi::oreach_media_android_host_snapshot_v1(handle, out, e)
                })
            })();
            if result.is_err() {
                if owns_handle {
                    inner.close_locked()?;
                }
                let mut pending = inner.pending.lock().unwrap();
                if pending
                    .as_ref()
                    .is_some_and(|(_, flag)| Arc::ptr_eq(flag, &cancelled))
                {
                    pending.take();
                }
            }
            result
        })
    }
    fn arm_pairing(
        &self,
        lease: Arc<SessionLease>,
        attempt: AttemptKey,
        request: PairPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, ()> {
        let inner = self.inner.clone();
        worker::run(move || {
            lease.validate()?;
            attempt.validate()?;
            request.validate()?;
            if operation.cancellation.is_cancelled() {
                return Err(native::error(
                    MediaErrorCode::Cancelled,
                    MediaStage::Pairing,
                    "配对操作已取消",
                ));
            }
            let _control = inner.control.lock().unwrap();
            let active = inner.active.lock().unwrap();
            let state = active.as_ref().ok_or_else(|| {
                native::error(
                    MediaErrorCode::InvalidState,
                    MediaStage::Pairing,
                    "host 未准备",
                )
            })?;
            state.context.validate_for(&lease)?;
            if attempt.media_id != state.context.media_id
                || attempt.generation != state.context.generation
            {
                return Err(native::error(
                    MediaErrorCode::StaleGeneration,
                    MediaStage::Pairing,
                    "配对世代不匹配",
                ));
            }
            drop(active);
            native::json_call(
                &NativeHostArm {
                    schema_version: SchemaVersion,
                    attempt,
                    request,
                },
                |j, e| unsafe {
                    abi::oreach_media_android_host_arm_pairing_v1(
                        inner.handle.load(Ordering::Acquire),
                        j,
                        e,
                    )
                },
            )
        })
    }
    fn submit_pairing_pin(
        &self,
        lease: Arc<SessionLease>,
        request: PairingPin,
        operation: OperationContext,
    ) -> MediaFuture<'_, ()> {
        let inner = self.inner.clone();
        worker::run(move || {
            lease.validate()?;
            request.validate()?;
            let _control = inner.control.lock().unwrap();
            let active = inner.active.lock().unwrap();
            let state = active.as_ref().ok_or_else(|| {
                native::error(
                    MediaErrorCode::InvalidState,
                    MediaStage::Pairing,
                    "host 未准备",
                )
            })?;
            state.context.validate_for(&lease)?;
            if request.media_id != state.context.media_id
                || request.generation != state.context.generation
            {
                return Err(native::error(
                    MediaErrorCode::StaleGeneration,
                    MediaStage::Pairing,
                    "旧配对请求",
                ));
            }
            let state_context = state.context.clone();
            drop(active);
            let watch = Arc::new((Mutex::new(false), Condvar::new()));
            let waiter = Self::watch(
                inner.handle.load(Ordering::Acquire),
                state_context,
                lease.clone(),
                operation,
                Arc::new(AtomicBool::new(false)),
                watch.clone(),
            );
            let result = native::json_call(&request, |j, e| unsafe {
                abi::oreach_media_android_host_submit_pairing_pin_v1(
                    inner.handle.load(Ordering::Acquire),
                    j,
                    e,
                )
            });
            *watch.0.lock().unwrap() = true;
            watch.1.notify_all();
            let _ = waiter.join();
            result?;
            lease.validate()
        })
    }
    fn cancel_pairing(&self, attempt: &AttemptKey) -> MediaResult<()> {
        attempt.validate()?;
        native::json_call(
            &NativeAttemptRequest {
                schema_version: SchemaVersion,
                attempt: attempt.clone(),
            },
            |j, e| unsafe {
                abi::oreach_media_android_host_cancel_pairing_v1(
                    self.inner.handle.load(Ordering::Acquire),
                    j,
                    e,
                )
            },
        )
    }
    fn interrupt(&self, context: &MediaContext) {
        self.inner.cancel_context(context);
    }
    fn stop(&self, context: MediaContext, _reason: StopReason) -> MediaFuture<'_, ()> {
        // stop 允许租约已撤销，但不接受另一会话的 context。
        let matches = self.inner.cancel_context(&context);
        let inner = self.inner.clone();
        worker::run(move || {
            let _control = inner.control.lock().unwrap();
            let valid = matches
                && inner
                    .pending
                    .lock()
                    .unwrap()
                    .as_ref()
                    .map(|(c, _)| *c == context)
                    .unwrap_or(true);
            if !valid {
                return Err(native::error(
                    MediaErrorCode::StaleGeneration,
                    MediaStage::Stop,
                    "停止请求属于旧会话",
                ));
            }
            inner.close_locked()
        })
    }
}
