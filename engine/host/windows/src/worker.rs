// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    audio_capabilities, codec,
    config::{HostPaths, PrivateConfig},
    display,
    error::{cancelled, fail, io},
    input_capabilities, native,
    pairing::Pairing,
    ports,
    process::{SunshineProcess, Wake},
};
use futures_channel::oneshot;
use oreach_media_api::*;
use std::{
    net::Ipv4Addr,
    sync::{mpsc, Arc, Mutex},
    thread::{self, JoinHandle},
    time::{Duration, Instant},
};

pub(super) type Reply<T> = oneshot::Sender<MediaResult<T>>;
pub(super) enum Command {
    Stream(crate::stream_change::Action),
    Prepare(HostPrepare, OperationContext, Reply<HostPrepared>),
    Arm(
        Arc<SessionLease>,
        AttemptKey,
        PairPrepare,
        OperationContext,
        Reply<()>,
    ),
    Pin(Arc<SessionLease>, PairingPin, OperationContext, Reply<()>),
    Completed(Arc<SessionLease>, PairingMessage, Reply<()>),
    Stop(MediaContext, Reply<()>),
    Shutdown,
}
#[derive(Default)]
pub(super) struct Control {
    pub(super) context: Option<MediaContext>,
    pub(super) stop: bool,
    pub(super) restart: bool,
    ready: Option<HostPrepared>,
    attempt: Option<AttemptKey>,
    pub(super) route: Option<Arc<RouteLease>>,
    pid: Option<u32>,
    pub(super) observation: Option<Arc<Mutex<crate::observation::Observation>>>,
    pub(super) stream_ready: bool,
    pub(super) display_switch: bool,
}
pub(super) struct Shared {
    pub(super) control: Mutex<Control>,
    pub(super) wake: Arc<Wake>,
    pub(super) super_screen: Mutex<Option<Arc<dyn crate::SuperScreenController>>>,
}
pub(super) struct Session {
    pub(super) request: HostPrepare,
    pub(super) operation: OperationContext,
    config: PrivateConfig,
    pub(super) process: SunshineProcess,
    pairing: Pairing,
    active: u64,
    disconnected: u64,
    audio: AudioCapabilities,
    display_check: Instant,
    pub(super) super_screen: bool,
    pub(super) original_displays: Vec<DisplayInfo>,
}

/// 一个实例管理一个受控进程；同一私有状态目录有排他文件锁。
/// routes.close 在专用线程 block_on，路由实现应在其运行时内安排任务并返回可等待 future。
pub struct WindowsHost {
    paths: HostPaths,
    pub(super) shared: Arc<Shared>,
    commands: mpsc::Sender<Command>,
    worker: Mutex<Option<JoinHandle<()>>>,
}
impl WindowsHost {
    pub fn new(paths: HostPaths, routes: Arc<dyn GameStreamRoute>) -> MediaResult<Self> {
        let (commands, receive) = mpsc::channel();
        let shared = Arc::new(Shared {
            control: Mutex::new(Control::default()),
            wake: Arc::new(Wake::default()),
            super_screen: Mutex::new(None),
        });
        let actor_shared = shared.clone();
        let actor_paths = paths.clone();
        let worker = thread::Builder::new()
            .name("oreach-windows-host".into())
            .spawn(move || {
                Worker {
                    paths: actor_paths,
                    routes,
                    shared: actor_shared,
                    session: None,
                }
                .run(receive);
            })
            .map_err(|e| io(MediaStage::HostPrepare, "启动 host 管理线程失败", e))?;
        Ok(Self {
            paths,
            shared,
            commands,
            worker: Mutex::new(Some(worker)),
        })
    }
    pub fn set_super_screen_controller(&self, controller: Arc<dyn crate::SuperScreenController>) {
        *self.shared.super_screen.lock().unwrap() = Some(controller);
    }

    pub(super) fn current_display(&self) -> Option<DisplayInfo> {
        let control = self.shared.control.lock().unwrap();
        if !control.display_switch || control.stop || control.restart {
            return None;
        }
        Some(control.ready.as_ref()?.offer.display.clone())
    }
    pub fn prepare(
        &self,
        request: HostPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostPrepared> {
        <Self as HostBackend>::prepare(self, request, operation)
    }
    /// 必须在发布 offer/允许 getservercert 前绑定当前 host route；取消会先关闭并 join 此路由。
    pub fn bind_route(&self, context: &MediaContext, route: Arc<RouteLease>) -> MediaResult<()> {
        route.validate()?;
        let mut control = self.shared.control.lock().unwrap();
        let ready = control.ready.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Route,
                "host 尚未就绪",
            )
        })?;
        if control.stop
            || control.restart
            || &ready.context != context
            || &route.descriptor().context != context
            || route.descriptor().endpoint != ready.endpoint
        {
            return Err(fail(
                MediaErrorCode::StaleGeneration,
                MediaStage::Route,
                "路由不属于当前 host",
            ));
        }
        if control.route.is_some() {
            return Err(fail(
                MediaErrorCode::Busy,
                MediaStage::Route,
                "host 路由已经绑定",
            ));
        }
        control.route = Some(route);
        Ok(())
    }
    /// 接收经授权 client 的 completed；PIN 写入不会调用此入口或产生 verified。
    pub fn pairing_completed(
        &self,
        lease: Arc<SessionLease>,
        message: PairingMessage,
    ) -> MediaFuture<'_, ()> {
        self.dispatch(|reply| Command::Completed(lease, message, reply))
    }
    /// 配对取消重启后由管理器读取新 Ready，再建立新 route；旧 route 不复用。
    pub fn prepared(&self) -> Option<HostPrepared> {
        let control = self.shared.control.lock().unwrap();
        if control.stop || control.restart {
            return None;
        }
        let seen = control.observation.as_ref()?.lock().unwrap();
        let encoder = seen.ready_encoder().ok()??;
        let mut ready = control.ready.clone()?;
        ready.offer.codecs = vec![codec(&encoder)];
        Some(ready)
    }
    /// 本机诊断不包含 PIN、客户端证书或完整日志；供云端生命周期证据采集。
    pub fn diagnostics(&self) -> serde_json::Value {
        let control = self.shared.control.lock().unwrap();
        let seen = control.observation.as_ref().map(|v| v.lock().unwrap());
        serde_json::json!({"pid":control.pid, "restarting":control.restart, "stopping":control.stop,
            "prompt_count":seen.as_ref().map(|v| v.prompts).unwrap_or(0),
            "encoder":seen.as_ref().and_then(|v| v.encoder.as_ref().map(|e| e.implementation())),
            "encoder_hardware":seen.as_ref().and_then(|v| v.encoder.as_ref().and_then(|e| e.hardware())),
            "stream_modes":seen.as_ref().map(|v| v.modes.diagnostics()),
            "stream_change":seen.as_ref().map(|v| v.stream.diagnostics()),
            "diagnostics":seen.as_ref().map(|v| v.diagnostics.iter().cloned().collect::<Vec<_>>()).unwrap_or_default()})
    }
    pub(super) fn dispatch<T: Send + 'static>(
        &self,
        command: impl FnOnce(Reply<T>) -> Command,
    ) -> MediaFuture<'_, T> {
        let (send, receive) = oneshot::channel();
        let result = self.commands.send(command(send));
        self.shared.wake.notify();
        Box::pin(async move {
            result.map_err(|_| {
                fail(
                    MediaErrorCode::InvalidState,
                    MediaStage::Stop,
                    "host 工作线程已结束",
                )
            })?;
            receive.await.map_err(|_| {
                fail(
                    MediaErrorCode::Internal,
                    MediaStage::Stop,
                    "host 操作结果通道已关闭",
                )
            })?
        })
    }
}
impl HostBackend for WindowsHost {
    fn capabilities(&self) -> RoleCapabilities {
        let displays = display::enumerate_displays();
        let resource = self.paths.validate();
        let ready = self.prepared();
        let reason = resource.err().or_else(|| displays.as_ref().err().cloned());
        RoleCapabilities {
            compiled: true,
            available: reason.is_none(),
            reason,
            permissions: vec![PermissionCapability {
                name: "普通交互桌面；不支持安全桌面及更高完整性窗口输入".into(),
                state: PermissionState::NotRequired,
            }],
            max_sessions: 1,
            codecs: ready.map(|v| v.offer.codecs).unwrap_or_default(),
            input: input_capabilities(true),
            audio: self
                .prepared()
                .map(|v| v.offer.audio)
                .unwrap_or_else(audio_capabilities),
            displays: displays
                .unwrap_or_default()
                .into_iter()
                .map(|v| v.info)
                .collect(),
        }
    }
    fn prepare(
        &self,
        request: HostPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostPrepared> {
        let validation = request.validate().and_then(|_| {
            if request.endpoint.address != Ipv4Addr::LOCALHOST || request.endpoint.base_port < 1029
            {
                return Err(fail(
                    MediaErrorCode::InvalidInput,
                    MediaStage::HostPrepare,
                    "Windows Sunshine 要求 127.0.0.1 且 base_port 为 1029..=65514",
                ));
            }
            if request.options.capture_id.is_some()
                || !matches!(request.options.audio, AudioMode::Muted | AudioMode::Stereo)
            {
                return Err(fail(
                    MediaErrorCode::Unsupported,
                    MediaStage::HostPrepare,
                    "Windows host 支持静音或立体声；capture_id 不适用",
                ));
            }
            if operation.cancellation.is_cancelled() {
                return Err(cancelled());
            }
            Ok(())
        });
        if let Err(error) = validation {
            return Box::pin(async move { Err(error) });
        }
        let mut control = self.shared.control.lock().unwrap();
        if control.context.is_some() {
            return Box::pin(async {
                Err(fail(
                    MediaErrorCode::Busy,
                    MediaStage::HostPrepare,
                    "Windows host 尚未完全停止",
                ))
            });
        }
        control.context = Some(request.context.clone());
        control.stop = false;
        control.restart = false;
        // 与 interrupt/stop 原子排序，避免先收到 stop 再执行尚未入队的 prepare。
        let future = self.dispatch(|reply| Command::Prepare(request, operation, reply));
        drop(control);
        future
    }
    fn arm_pairing(
        &self,
        lease: Arc<SessionLease>,
        attempt: AttemptKey,
        request: PairPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, ()> {
        self.dispatch(|reply| Command::Arm(lease, attempt, request, operation, reply))
    }
    fn submit_pairing_pin(
        &self,
        lease: Arc<SessionLease>,
        request: PairingPin,
        operation: OperationContext,
    ) -> MediaFuture<'_, ()> {
        self.dispatch(|reply| Command::Pin(lease, request, operation, reply))
    }
    fn cancel_pairing(&self, attempt: &AttemptKey) -> MediaResult<()> {
        let mut control = self.shared.control.lock().unwrap();
        if control.attempt.as_ref() != Some(attempt) {
            return Err(fail(
                MediaErrorCode::StaleGeneration,
                MediaStage::Pairing,
                "取消请求不是当前 attempt",
            ));
        }
        control.restart = true;
        control.ready = None;
        if let Some(route) = &control.route {
            route.cancel();
        }
        self.shared.wake.notify();
        Ok(())
    }
    fn interrupt(&self, context: &MediaContext) {
        let mut control = self.shared.control.lock().unwrap();
        if control.context.as_ref() == Some(context) {
            control.stop = true;
            control.ready = None;
            if let Some(route) = &control.route {
                route.cancel();
            }
            self.shared.wake.notify();
        }
    }
    fn stop(&self, context: MediaContext, _reason: StopReason) -> MediaFuture<'_, ()> {
        self.interrupt(&context);
        self.dispatch(|reply| Command::Stop(context, reply))
    }
}
impl Drop for WindowsHost {
    fn drop(&mut self) {
        {
            let mut control = self.shared.control.lock().unwrap();
            control.stop = true;
            if let Some(route) = &control.route {
                route.cancel();
            }
        }
        let _ = self.commands.send(Command::Shutdown);
        self.shared.wake.notify();
        if let Some(worker) = self.worker.lock().unwrap().take() {
            let _ = worker.join();
        }
    }
}

pub(super) struct Worker {
    paths: HostPaths,
    routes: Arc<dyn GameStreamRoute>,
    pub(super) shared: Arc<Shared>,
    pub(super) session: Option<Session>,
}
impl Worker {
    pub(super) fn check(
        &self,
        lease: &SessionLease,
        operation: Option<&OperationContext>,
        pairing: bool,
    ) -> MediaResult<()> {
        lease.validate()?;
        if lease.is_cancelled() || operation.is_some_and(|v| v.cancellation.is_cancelled()) {
            return Err(cancelled());
        }
        let control = self.shared.control.lock().unwrap();
        if control.stop || (pairing && control.restart) {
            return Err(cancelled());
        }
        Ok(())
    }
    fn run(&mut self, receive: mpsc::Receiver<Command>) {
        loop {
            match receive.try_recv() {
                Ok(Command::Stream(action)) => self.stream_command(action),
                Ok(Command::Prepare(request, operation, reply)) => {
                    let result = self.prepare(request, operation);
                    if result.is_err() {
                        if let Err(error) = self.cleanup() {
                            self.emit(BackendEvent::Error(error));
                        }
                    }
                    let _ = reply.send(result);
                }
                Ok(Command::Arm(lease, attempt, request, operation, reply)) => {
                    let _ = reply.send(self.arm(lease, attempt, request, operation));
                }
                Ok(Command::Pin(lease, request, operation, reply)) => {
                    let result = self.pin(&lease, &request, &operation);
                    // 无效/旧 PIN 不得破坏正在工作的另一个 attempt。
                    if result.as_ref().err().is_some_and(|e| {
                        matches!(
                            e.code,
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
                    let _ = reply.send(result);
                }
                Ok(Command::Completed(lease, message, reply)) => {
                    let _ = reply.send(self.completed(&lease, message));
                }
                Ok(Command::Stop(context, reply)) => {
                    let current = self.shared.control.lock().unwrap().context.clone();
                    let result = if current.is_none() {
                        Ok(())
                    } else if current.as_ref() != Some(&context) {
                        Err(fail(
                            MediaErrorCode::StaleGeneration,
                            MediaStage::Stop,
                            "停止请求不是当前 host",
                        ))
                    } else {
                        self.cleanup()
                    };
                    let _ = reply.send(result);
                }
                Ok(Command::Shutdown) | Err(mpsc::TryRecvError::Disconnected) => {
                    let _ = self.cleanup();
                    break;
                }
                Err(mpsc::TryRecvError::Empty) => self.shared.wake.wait(Duration::from_millis(25)),
            }
            self.maintenance();
        }
    }
    fn prepare(
        &mut self,
        request: HostPrepare,
        operation: OperationContext,
    ) -> MediaResult<HostPrepared> {
        self.check(&request.lease, Some(&operation), false)?;
        let display = display::select(&request.options.display_id)?;
        let super_screen = display.info.virtual_display
            && self
                .shared
                .super_screen
                .lock()
                .unwrap()
                .as_ref()
                .is_some_and(|controller| {
                    controller.active(&request.lease, &display.info.display_id)
                });
        // 上一个持有者刚退出时端口可能尚未释放；等待期间保持可取消，超时仍报告冲突。
        ports::wait_free(&request.endpoint, || {
            self.check(&request.lease, Some(&operation), false)
        })?;
        let audio = if request.options.audio == AudioMode::Muted {
            crate::audio::muted_capabilities()
        } else {
            crate::audio::probe()?
        };
        let config = PrivateConfig::create(
            &self.paths,
            &request.endpoint,
            &display,
            request.options.allow_input,
            request.options.audio,
        )?;
        let process = self
            .check(&request.lease, Some(&operation), false)
            .and_then(|_| SunshineProcess::spawn(&self.paths, &config, self.shared.wake.clone()));
        let process = match process {
            Ok(value) => value,
            Err(error) => {
                config.clear_temporary()?;
                return Err(error);
            }
        };
        {
            let mut control = self.shared.control.lock().unwrap();
            control.pid = Some(process.child.pid);
            control.observation = Some(process.observation.clone());
        }
        self.session = Some(Session {
            request,
            operation,
            config,
            process,
            pairing: Pairing::default(),
            active: 0,
            disconnected: 0,
            audio,
            display_check: Instant::now(),
            super_screen,
            original_displays: Vec::new(),
        });
        self.finish_ready(display.info)
    }
    fn finish_ready(&mut self, display: DisplayInfo) -> MediaResult<HostPrepared> {
        let session = self.session.as_ref().unwrap();
        let encoder = session.process.ready(&session.request.endpoint, || {
            self.check(&session.request.lease, Some(&session.operation), false)
        })?;
        native::normal_desktop()?;
        self.initialize_stream()?;
        let context = session.request.context.clone();
        let prepared = HostPrepared {
            schema_version: SchemaVersion,
            context: context.clone(),
            endpoint: session.request.endpoint.clone(),
            offer: MediaOffer {
                schema_version: SchemaVersion,
                media_id: context.wire_media_id,
                session_id: context.session_id.clone(),
                generation: context.generation,
                role: MediaRole::Host,
                protocol: "gamestream".into(),
                base_port: session.request.endpoint.base_port,
                server_certificate_sha256: session.config.fingerprint()?,
                app: AppSelection {
                    app_id: None,
                    app_name: "Desktop".into(),
                },
                display,
                codecs: vec![codec(&encoder)],
                input: input_capabilities(session.request.options.allow_input),
                audio: session.audio.clone(),
            },
        };
        prepared
            .offer
            .validate_for(session.request.lease.descriptor())?;
        self.check(&session.request.lease, Some(&session.operation), false)?;
        let mut control = self.shared.control.lock().unwrap();
        if control.stop {
            return Err(cancelled());
        }
        control.ready = Some(prepared.clone());
        Ok(prepared)
    }
    pub(super) fn authorize(&self, lease: &SessionLease) -> MediaResult<()> {
        let session = self.session.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "host 未启动",
            )
        })?;
        session.request.context.validate_for(lease)?;
        session.request.lease.validate()?;
        if session.request.lease.descriptor() != lease.descriptor() {
            return Err(fail(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "操作租约不是已接受的 peer",
            ));
        }
        Ok(())
    }
    fn arm(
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
    fn pin(
        &mut self,
        lease: &SessionLease,
        request: &PairingPin,
        operation: &OperationContext,
    ) -> MediaResult<()> {
        self.authorize(lease)?;
        self.session.as_ref().unwrap().pairing.check_pin(request)?;
        loop {
            self.check(lease, Some(operation), true)?;
            let session = self.session.as_ref().unwrap();
            session.process.alive()?;
            let attempt = session.pairing.check_pin(request)?;
            if attempt.cancellation.is_cancelled() {
                return Err(cancelled());
            }
            if Instant::now() >= attempt.deadline {
                return Err(fail(
                    MediaErrorCode::Timeout,
                    MediaStage::Pairing,
                    "等待真实 PIN 提示超时",
                ));
            }
            let prompts = session.process.observation.lock().unwrap().prompts;
            if prompts > attempt.prompt_before + 1 {
                return Err(fail(
                    MediaErrorCode::PairingAmbiguous,
                    MediaStage::Pairing,
                    "同时出现多个 PIN 提示",
                ));
            }
            if prompts == attempt.prompt_before + 1 {
                if session
                    .process
                    .observation
                    .lock()
                    .unwrap()
                    .pending_client
                    .as_deref()
                    != Some(attempt.request.client_unique_id.as_str())
                {
                    return Err(fail(
                        MediaErrorCode::PairingAmbiguous,
                        MediaStage::Pairing,
                        "上游 PIN 提示的客户端不属于当前已授权 attempt",
                    ));
                }
                // 与取消入口使用同一短锁；核验租约后仅写五字节，绝不在此锁中等待提示。
                let control = self.shared.control.lock().unwrap();
                if control.stop || control.restart {
                    return Err(cancelled());
                }
                lease.validate()?;
                self.session.as_ref().unwrap().request.lease.validate()?;
                if operation.cancellation.is_cancelled() {
                    return Err(cancelled());
                }
                control.route.as_ref().ok_or_else(cancelled)?.validate()?;
                let session = self.session.as_mut().unwrap();
                session.process.submit(&request.pin)?;
                session.pairing.current.as_mut().unwrap().submitted = true;
                drop(control);
                self.emit(BackendEvent::PairingSubmitted {
                    attempt_id: request.attempt_id.clone(),
                });
                return Ok(());
            }
            self.shared.wake.wait(Duration::from_millis(25));
        }
    }
    fn completed(&mut self, lease: &SessionLease, message: PairingMessage) -> MediaResult<()> {
        self.authorize(lease)?;
        self.check(lease, None, true)?;
        let session = self.session.as_mut().unwrap();
        let attempt = session.pairing.current.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "没有当前配对",
            )
        })?;
        message.validate_for(lease, &session.request.context, &attempt.key.attempt_id)?;
        if !attempt.submitted {
            return Err(fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "尚未向上游提交 PIN",
            ));
        }
        let PairingPayload::Completed { success, error } = message.payload else {
            return Err(fail(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "要求 pair.completed 消息",
            ));
        };
        let result = if success { Ok(()) } else { Err(error.unwrap()) };
        let attempt_id = attempt.key.attempt_id.clone();
        session.pairing.current.take();
        {
            let mut control = self.shared.control.lock().unwrap();
            control.attempt = None;
            if !success {
                control.restart = true;
                control.ready = None;
            }
        }
        self.emit(BackendEvent::PairingVerified { attempt_id, result });
        Ok(())
    }
    fn close_route(&self) -> MediaResult<()> {
        let route = self.shared.control.lock().unwrap().route.clone();
        if let Some(route) = route {
            route.cancel();
            futures_executor::block_on(self.routes.close(route))?;
            self.shared.control.lock().unwrap().route = None;
        }
        Ok(())
    }
    fn cleanup(&mut self) -> MediaResult<()> {
        self.shared.control.lock().unwrap().ready = None;
        // 即使路由 close 报错也先停止输入来源；保留 session 和 busy 以便再次 stop。
        let route_result = self.close_route();
        let process_result = self
            .session
            .as_mut()
            .map(|s| s.process.stop())
            .unwrap_or(Ok(()));
        route_result?;
        process_result?;
        self.restore_super_screen()?;
        if let Some(session) = &self.session {
            session.config.clear_temporary()?;
        }
        self.session.take();
        *self.shared.control.lock().unwrap() = Control::default();
        Ok(())
    }
    fn restart(&mut self) -> MediaResult<()> {
        self.shared.control.lock().unwrap().stream_ready = false;
        self.shared.control.lock().unwrap().ready = None;
        let route_result = self.close_route();
        let session = self.session.as_mut().unwrap();
        let process_result = session.process.stop();
        route_result?;
        process_result?;
        session.pairing.current.take();
        session.active = 0;
        session.disconnected = 0;
        let display = display::select(&session.request.options.display_id)?;
        let lease = session.request.lease.clone();
        self.check(&lease, None, false)?;
        let session = self.session.as_mut().unwrap();
        session.process =
            SunshineProcess::spawn(&self.paths, &session.config, self.shared.wake.clone())?;
        {
            let mut control = self.shared.control.lock().unwrap();
            control.pid = Some(session.process.child.pid);
            control.observation = Some(session.process.observation.clone());
        }
        self.finish_ready(display.info)?;
        let mut control = self.shared.control.lock().unwrap();
        control.restart = false;
        control.attempt = None;
        Ok(())
    }
    pub(super) fn emit(&self, event: BackendEvent) {
        if let Some(session) = &self.session {
            session
                .operation
                .events
                .emit(&session.request.context, event);
        }
    }
    fn maintenance(&mut self) {
        if self.session.is_none() {
            return;
        }
        let stopping = self.shared.control.lock().unwrap().stop;
        if stopping {
            if let Err(error) = self.cleanup() {
                self.emit(BackendEvent::Error(error));
            }
            return;
        }
        let display_result = {
            let session = self.session.as_mut().unwrap();
            if session.display_check.elapsed() >= Duration::from_millis(500) {
                session.display_check = Instant::now();
                display::select(&session.request.options.display_id).map(|_| ())
            } else {
                Ok(())
            }
        };
        let session = self.session.as_ref().unwrap();
        // launch 的新轮次期间暂不发布能力；失败或有界超时沿原清理路径停止。
        let capture_result = {
            let seen = session.process.observation.lock().unwrap();
            // 断开仍交给下面原有 PeerClosed 分支，不改变停止原因。
            if seen.disconnected > session.disconnected {
                Ok(())
            } else {
                seen.ready_encoder().map(|_| ())
            }
        };
        let health = self
            .check(&session.request.lease, Some(&session.operation), false)
            .and_then(|_| session.process.alive())
            .and_then(|_| native::normal_desktop())
            .and(display_result)
            .and(capture_result);
        if let Err(error) = health {
            self.emit(BackendEvent::Error(error));
            self.emit(BackendEvent::StopRequested(StopReason::Failed));
            self.shared.control.lock().unwrap().stop = true;
            let _ = self.cleanup();
            return;
        }
        let expired = session
            .pairing
            .current
            .as_ref()
            .is_some_and(|a| Instant::now() >= a.deadline);
        let pair_cancelled = session
            .pairing
            .current
            .as_ref()
            .is_some_and(|a| a.cancellation.is_cancelled());
        if expired {
            self.emit(BackendEvent::Error(fail(
                MediaErrorCode::Timeout,
                MediaStage::Pairing,
                "配对握手超时，正在回收本轮路由",
            )));
        }
        if expired || pair_cancelled || self.shared.control.lock().unwrap().restart {
            self.shared.control.lock().unwrap().restart = true;
            if let Err(error) = self.restart() {
                self.emit(BackendEvent::Error(error));
                self.emit(BackendEvent::StopRequested(StopReason::Failed));
                self.shared.control.lock().unwrap().stop = true;
                let _ = self.cleanup();
            }
            return;
        }
        let session = self.session.as_mut().unwrap();
        let (active, disconnected) = {
            let seen = session.process.observation.lock().unwrap();
            (seen.active, seen.disconnected)
        };
        if active > session.active {
            let p = &session.request.endpoint.ports;
            let ok = [p.video, p.control, p.audio]
                .into_iter()
                .all(|port| ports::udp_owned(session.process.child.pid, port).unwrap_or(false));
            if ok {
                session.active = active;
                self.emit(BackendEvent::HostActive);
            }
        }
        let session = self.session.as_mut().unwrap();
        if disconnected > session.disconnected {
            session.disconnected = disconnected;
            self.emit(BackendEvent::StopRequested(StopReason::PeerClosed));
            self.shared.control.lock().unwrap().stop = true;
            let _ = self.cleanup();
        }
    }
}
