// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::{cancelled, fail},
    process::stream_id,
    worker::{Command, Reply, WindowsHost, Worker},
};
use oreach_media_api::*;
use serde_json::{json, Value};
use std::{
    num::NonZeroU64,
    sync::Arc,
    time::{Duration, Instant},
};

pub(super) enum Action {
    Bitrate(Arc<SessionLease>, StreamKey, u32, Reply<Option<u32>>),
    Prepare(
        Arc<SessionLease>,
        StreamPrepare,
        OperationContext,
        Reply<StreamPermit>,
    ),
    Drain(StreamPermit, OperationContext, Reply<HostQuiescent>),
    Abort(StreamPermit, Reply<bool>),
    Finish(StreamPermit, Reply<()>),
}
struct SourceSession {
    serial: NonZeroU64,
    revision: StreamRevision,
    permit: Option<StreamRequestId>,
    receipt: Option<HostStreamReceiptV2>,
}
pub(crate) struct ExpectedDisconnect {
    permit: StreamPermit,
    from: StreamRevision,
    options: StreamOptions,
    display_id: Option<String>,
    deadline: Instant,
    disconnected: bool,
    joined: bool,
    draining: bool,
}
#[derive(Default)]
pub(crate) struct StreamState {
    instance: Option<StreamRequestId>,
    context: Option<MediaContext>,
    lease: Option<Arc<SessionLease>>,
    sequence: u64,
    last_serial: u64,
    current: Option<SourceSession>,
    expected: Option<ExpectedDisconnect>,
    retired: bool,
}
pub(crate) enum Effect {
    None,
    Clear,
    Quiescent,
    Disconnect,
    Failed,
}
fn invalid(detail: &str) -> MediaError {
    fail(MediaErrorCode::InvalidState, MediaStage::Request, detail)
}
fn keys(v: &Value, names: &[&str]) -> bool {
    v.as_object()
        .is_some_and(|o| o.len() == names.len() && names.iter().all(|k| o.contains_key(*k)))
}
impl StreamState {
    pub fn new(instance: String) -> Self {
        Self {
            instance: StreamRequestId::new(instance).ok(),
            ..Self::default()
        }
    }
    pub fn initialize(&mut self, context: MediaContext, lease: Arc<SessionLease>) {
        self.context = Some(context);
        self.lease = Some(lease);
    }
    pub fn retire(&mut self) {
        self.retired = true;
        self.current = None;
    }
    pub fn health(&self) -> MediaResult<()> {
        if self.retired {
            return Err(invalid("主机流观察已退役"));
        }
        if let Some(expected) = &self.expected {
            if Instant::now() >= expected.deadline
                && (expected.disconnected || expected.joined || expected.draining)
            {
                return Err(fail(
                    MediaErrorCode::Timeout,
                    MediaStage::Request,
                    "流切换断开窗口已超时",
                ));
            }
        }
        Ok(())
    }
    pub fn diagnostics(&self) -> Value {
        json!({"process_instance":self.instance,"sequence":self.sequence,"retired":self.retired,
            "session_serial":self.current.as_ref().map(|s| s.serial),
            "stream_revision":self.current.as_ref().map(|s| s.revision),
            "observation":self.current.as_ref().and_then(|s| s.receipt.as_ref()),
            "permit_id":self.expected.as_ref().map(|e| &e.permit.permit_id),
            "old_host_joined":self.expected.as_ref().is_some_and(|e| e.joined)})
    }
    pub fn feed(&mut self, message: &str) -> Effect {
        if self.retired {
            return Effect::Failed;
        }
        let result = serde_json::from_str::<Value>(message)
            .ok()
            .and_then(|v| self.event(&v));
        match result {
            Some(v) => v,
            None => {
                self.retire();
                Effect::Failed
            }
        }
    }
    fn event(&mut self, v: &Value) -> Option<Effect> {
        if !keys(
            v,
            &[
                "event",
                "process_instance",
                "sequence",
                "session_serial",
                "stream_revision",
                "permit_id",
                "observation",
            ],
        ) || self.instance.as_ref()?.as_str() != v["process_instance"].as_str()?
        {
            return None;
        }
        let sequence = v["sequence"].as_u64().filter(|v| *v > 0)?;
        if sequence <= self.sequence {
            return Some(Effect::None);
        }
        if sequence != self.sequence + 1 {
            return None;
        }
        self.sequence = sequence;
        let serial = NonZeroU64::new(v["session_serial"].as_u64()?)?;
        let revision = NonZeroU64::new(v["stream_revision"].as_u64()?)?;
        let permit: Option<StreamRequestId> =
            serde_json::from_value(v["permit_id"].clone()).ok()?;
        match v["event"].as_str()? {
            "allocated" => {
                if serial.get() <= self.last_serial || !v["observation"].is_null() {
                    return None;
                }
                if self.last_serial == 0 {
                    if revision.get() != 1 || permit.is_some() || self.context.is_none() {
                        return None;
                    }
                } else {
                    let e = self.expected.as_ref()?;
                    if !e.joined
                        || !e.draining
                        || Instant::now() >= e.deadline
                        || revision != e.permit.key.revision
                        || permit.as_ref() != Some(&e.permit.permit_id)
                    {
                        return None;
                    }
                }
                self.last_serial = serial.get();
                self.current = Some(SourceSession {
                    serial,
                    revision,
                    permit,
                    receipt: None,
                });
                Some(Effect::Clear)
            }
            "disconnected" | "joined" => {
                let joined = v["event"] == "joined";
                if !v["observation"].is_null() {
                    return None;
                }
                if let Some(e) = &mut self.expected {
                    if serial == e.permit.old_session_serial
                        && revision == e.from
                        && permit.as_ref() == Some(&e.permit.permit_id)
                        && Instant::now() < e.deadline
                        && ((joined && !e.joined) || (!joined && !e.disconnected && !e.joined))
                    {
                        if joined {
                            e.joined = true;
                        } else {
                            e.disconnected = true;
                        }
                        if let Some(current) = &mut self.current {
                            current.receipt = None;
                        }
                        return Some(Effect::Quiescent);
                    }
                }
                self.retire();
                Some(Effect::Disconnect)
            }
            "configured" => {
                let current = self.current.as_mut()?;
                // 旧会话配置不能被重新贴上新permit；旧串号迟到不提升证据。
                if serial < current.serial {
                    return Some(Effect::None);
                }
                if serial != current.serial
                    || revision != current.revision
                    || permit != current.permit
                {
                    return None;
                }
                if self.expected.as_ref().is_some_and(|e| {
                    serial == e.permit.old_session_serial && (e.disconnected || e.joined)
                }) {
                    return Some(Effect::None);
                }
                let receipt: HostStreamReceiptV2 =
                    serde_json::from_value(v["observation"].clone()).ok()?;
                if receipt.process_instance != *self.instance.as_ref()?
                    || receipt.session_serial != serial
                    || receipt.source != HostStreamSourceV2::SunshineEncoderSession
                    || receipt.probe_round.is_none()
                {
                    return None;
                }
                if let Some(old) = &current.receipt {
                    if receipt.config_revision < old.config_revision {
                        return Some(Effect::None);
                    }
                    if receipt.config_revision == old.config_revision && receipt != *old {
                        return None;
                    }
                }
                current.receipt = Some(receipt);
                Some(Effect::None)
            }
            "failed" => {
                self.retire();
                Some(Effect::Failed)
            }
            _ => None,
        }
    }
    fn arm(&mut self, request: StreamPrepare) -> MediaResult<StreamPermit> {
        self.health()?;
        if let Some(e) = &self.expected {
            if e.permit.key == request.key
                && e.from == request.from_revision
                && e.options == request.options
                && e.display_id == request.display_id
                && Instant::now() < e.deadline
            {
                return Ok(e.permit.clone());
            }
            return Err(fail(
                MediaErrorCode::Busy,
                MediaStage::Request,
                "已有流切换许可",
            ));
        }
        let old = self
            .current
            .as_ref()
            .ok_or_else(|| invalid("没有已分配的当前主机流"))?;
        if self.context.as_ref() != Some(&request.key.context)
            || request.key.request_id.is_none()
            || old.revision != request.from_revision
            || request.key.revision <= request.from_revision
            || old.receipt.is_none()
        {
            return Err(invalid("切换请求不属于当前已观察主机流"));
        }
        let permit = StreamPermit {
            key: request.key,
            permit_id: stream_id()?,
            old_session_serial: old.serial,
        };
        self.expected = Some(ExpectedDisconnect {
            permit: permit.clone(),
            from: request.from_revision,
            options: request.options,
            display_id: request.display_id,
            deadline: Instant::now() + Duration::from_millis(STREAM_PREPARE_PERMIT_MS),
            disconnected: false,
            joined: false,
            draining: false,
        });
        Ok(permit)
    }
    fn expected(&self, permit: &StreamPermit) -> MediaResult<&ExpectedDisconnect> {
        self.health()?;
        self.lease
            .as_ref()
            .ok_or_else(|| invalid("流观察未绑定租约"))?
            .validate()?;
        self.expected
            .as_ref()
            .filter(|e| &e.permit == permit)
            .ok_or_else(|| invalid("流许可已失效"))
    }
    fn message(&self, permit: &StreamPermit, kind: &str) -> MediaResult<Value> {
        let e = self.expected(permit)?;
        let c = &permit.key.context;
        let mut v = json!({"schema":"oreach.host-stream.local","version":2,"kind":kind,
            "session_id":c.session_id,"generation":c.generation,"wire_media_id":c.wire_media_id,
            "request_id":permit.key.request_id,"from_stream_revision":e.from,"to_stream_revision":permit.key.revision,
            "permit_id":permit.permit_id,"old_session_serial":permit.old_session_serial});
        if kind == "arm" {
            v["options"] =
                serde_json::to_value(&e.options).map_err(|_| invalid("流选项序列化失败"))?;
        }
        Ok(v)
    }
    fn observe(&self, permit: &StreamPermit) -> MediaResult<Option<HostStreamObservation>> {
        let e = self.expected(permit)?;
        if !e.joined || !e.draining {
            return Ok(None);
        }
        let Some(current) = &self.current else {
            return Ok(None);
        };
        if current.serial <= permit.old_session_serial
            || current.revision != permit.key.revision
            || current.permit.as_ref() != Some(&permit.permit_id)
        {
            return Ok(None);
        }
        Ok(current.receipt.clone().map(|host| HostStreamObservation {
            permit: permit.clone(),
            host,
        }))
    }
}

impl HostStreamControl for WindowsHost {
    fn supported(&self) -> bool {
        let control = self.shared.control.lock().unwrap();
        control.stream_ready && !control.stop && !control.restart
    }
    fn supports_live_bitrate(&self) -> bool {
        let control = self.shared.control.lock().unwrap();
        control.live_bitrate && control.stream_ready && !control.stop && !control.restart
    }
    fn set_live_bitrate(
        &self,
        lease: Arc<SessionLease>,
        key: StreamKey,
        budget: u32,
    ) -> MediaFuture<'_, Option<u32>> {
        self.dispatch(|reply| Command::Stream(Action::Bitrate(lease, key, budget, reply)))
    }
    fn displays(&self, lease: &SessionLease) -> Option<StreamDisplayCatalog> {
        let active_display = self.current_display()?;
        let controller = self.shared.super_screen.lock().unwrap().clone();
        let super_screen_active = active_display.virtual_display
            && controller
                .as_ref()
                .is_some_and(|controller| controller.active(lease, &active_display.display_id));
        let displays = crate::display::enumerate_displays()
            .ok()?
            .into_iter()
            .map(|display| display.info)
            .filter(|display| {
                !super_screen_active || display.display_id != active_display.display_id
            })
            .collect();
        let super_screen_available = super_screen_active
            || controller
                .as_ref()
                .is_some_and(|controller| controller.available(lease));
        Some(StreamDisplayCatalog {
            displays,
            active_display,
            super_screen_available,
            super_screen_active,
        })
    }
    fn prepare(
        &self,
        lease: Arc<SessionLease>,
        request: StreamPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, StreamPermit> {
        self.dispatch(|reply| Command::Stream(Action::Prepare(lease, request, operation, reply)))
    }
    fn drain_and_arm(
        &self,
        permit: StreamPermit,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostQuiescent> {
        self.dispatch(|reply| Command::Stream(Action::Drain(permit, operation, reply)))
    }
    fn observe(&self, permit: &StreamPermit) -> MediaResult<Option<HostStreamObservation>> {
        let control = self.shared.control.lock().unwrap();
        if control.stop || control.restart || control.context.as_ref() != Some(&permit.key.context)
        {
            return Err(cancelled());
        }
        control.route.as_ref().ok_or_else(cancelled)?.validate()?;
        let seen = control
            .observation
            .as_ref()
            .ok_or_else(cancelled)?
            .lock()
            .unwrap();
        let observed = seen.stream.observe(permit)?;
        Ok(observed.filter(|o| seen.modes.matches_receipt(&o.host)))
    }
    fn abort_prepare(&self, permit: StreamPermit) -> MediaFuture<'_, bool> {
        self.dispatch(|reply| Command::Stream(Action::Abort(permit, reply)))
    }
    fn finish(&self, permit: StreamPermit) -> MediaFuture<'_, ()> {
        self.dispatch(|reply| Command::Stream(Action::Finish(permit, reply)))
    }
}
impl Worker {
    pub(super) fn stream_command(&mut self, action: Action) {
        match action {
            Action::Bitrate(lease, key, budget, reply) => {
                let _ = reply.send(self.set_encoder_bitrate(&lease, &key, budget));
            }
            Action::Prepare(lease, request, operation, reply) => {
                let _ = reply.send(self.prepare_stream(lease, request, operation));
            }
            Action::Drain(permit, operation, reply) => {
                let _ = reply.send(self.drain_stream(permit, operation));
            }
            Action::Abort(permit, reply) => {
                let _ = reply.send(self.abort_stream(permit));
            }
            Action::Finish(permit, reply) => {
                let _ = reply.send(self.finish_stream(permit));
            }
        }
    }
    fn set_encoder_bitrate(
        &self,
        lease: &SessionLease,
        key: &StreamKey,
        budget: u32,
    ) -> MediaResult<Option<u32>> {
        self.authorize(lease)?;
        key.context.validate_for(lease)?;
        self.stream_health(None)?;
        let session = self.session.as_ref().ok_or_else(cancelled)?;
        let q = json!({"schema":"oreach.host-stream.local","version":2,"kind":"set_bitrate",
            "session_id":key.context.session_id,"generation":key.context.generation,"wire_media_id":key.context.wire_media_id,
            "stream_revision":key.revision,"request_id":key.request_id,"budget_kbps":budget});
        let response = session
            .process
            .stream_command(&q, Duration::from_secs(4), || self.stream_health(None))?;
        if response["status"] == "unsupported" && response["error"].is_null() {
            return Ok(None);
        }
        let target = response["encoder_kbps"]
            .as_u64()
            .and_then(|v| u32::try_from(v).ok())
            .filter(|v| *v > 0);
        if response["status"] != "applied" || !response["error"].is_null() {
            return Err(invalid("主机编码器未确认码率调整"));
        }
        let target = target.ok_or_else(|| invalid("编码器未返回目标码率"))?;
        session
            .process
            .observation
            .lock()
            .unwrap()
            .modes
            .live_encoder_bitrate(target);
        Ok(Some(target))
    }
    pub(super) fn initialize_stream(&self) -> MediaResult<()> {
        let session = self.session.as_ref().ok_or_else(cancelled)?;
        if !session.process.has_stream_pipe() {
            return Ok(());
        }
        let c = &session.request.context;
        session
            .process
            .observation
            .lock()
            .unwrap()
            .stream
            .initialize(c.clone(), session.request.lease.clone());
        let request = json!({"schema":"oreach.host-stream.local","version":2,"kind":"initialize",
            "session_id":c.session_id,"generation":c.generation,"wire_media_id":c.wire_media_id,"stream_revision":1});
        let result = session
            .process
            .stream_command(&request, Duration::from_secs(5), || {
                self.stream_health(None)
            })?;
        if result["status"] != "pending"
            || !result["error"].is_null()
            || !session.process.observation.lock().unwrap().integration3
        {
            return Err(invalid("Sunshine集成3握手未完成"));
        }
        let mut control = self.shared.control.lock().unwrap();
        control.stream_ready = true;
        control.live_bitrate = result["live_bitrate"] == true;
        control.display_switch = result["display_switch"] == true;
        Ok(())
    }
    fn stream_health(&self, operation: Option<&OperationContext>) -> MediaResult<()> {
        let session = self.session.as_ref().ok_or_else(cancelled)?;
        // 配对失败重启在握手成功后才清restart；初始化沿原prepare的取消语义。
        let changing = self.shared.control.lock().unwrap().stream_ready;
        self.check(&session.request.lease, Some(&session.operation), changing)?;
        self.check(&session.request.lease, operation, changing)?;
        crate::native::normal_desktop()?;
        crate::display::select(&session.request.options.display_id)?;
        let seen = session.process.observation.lock().unwrap();
        seen.stream.health()?;
        seen.ready_encoder()?;
        drop(seen);
        let control = self.shared.control.lock().unwrap();
        // initialize发生在初次route绑定前；之后每次命令都必须验证原route。
        if control.stream_ready {
            control.route.as_ref().ok_or_else(cancelled)?.validate()?;
        }
        Ok(())
    }
    fn exchange(
        &self,
        permit: &StreamPermit,
        kind: &str,
        operation: Option<&OperationContext>,
        seconds: u64,
    ) -> MediaResult<Value> {
        self.stream_health(operation)?;
        let session = self.session.as_ref().ok_or_else(cancelled)?;
        let message = session
            .process
            .observation
            .lock()
            .unwrap()
            .stream
            .message(permit, kind)?;
        let result = session
            .process
            .stream_command(&message, Duration::from_secs(seconds), || {
                self.stream_health(operation)
            });
        if result.is_err() {
            // 管道失联/取消后未知命令是否完成，不能让未确认的native许可继续存活。
            self.shared.control.lock().unwrap().stop = true;
            self.emit(BackendEvent::StopRequested(StopReason::Failed));
        }
        result
    }
    fn prepare_stream(
        &mut self,
        lease: Arc<SessionLease>,
        request: StreamPrepare,
        operation: OperationContext,
    ) -> MediaResult<StreamPermit> {
        self.authorize(&lease)?;
        request.key.context.validate_for(&lease)?;
        self.stream_health(Some(&operation))?;
        if !self.shared.control.lock().unwrap().stream_ready {
            return Err(fail(
                MediaErrorCode::Unsupported,
                MediaStage::Request,
                "Sunshine不支持流切换",
            ));
        }
        request.options.validate()?;
        if let Some(display_id) = request.display_id.as_deref() {
            if !self.shared.control.lock().unwrap().display_switch {
                return Err(fail(
                    MediaErrorCode::Unsupported,
                    MediaStage::HostPrepare,
                    "当前采集组件不支持会话内切屏",
                ));
            }
            self.validate_display_change(display_id)?;
        }
        let seen = self.session.as_ref().unwrap().process.observation.clone();
        let permit = {
            let mut seen = seen.lock().unwrap();
            if !seen.modes.supports_options(&request.options) {
                return Err(fail(
                    MediaErrorCode::Unsupported,
                    MediaStage::Request,
                    "当前真实probe未接受完整流模式",
                ));
            }
            seen.stream.arm(request)?
        };
        let result = self.exchange(&permit, "arm", Some(&operation), 5)?;
        if result["status"] != "prepared" || !result["error"].is_null() {
            seen.lock().unwrap().stream.expected = None;
            return Err(invalid("主机拒绝准备当前流切换"));
        }
        self.stream_health(Some(&operation))?;
        Ok(permit)
    }
    fn drain_stream(
        &mut self,
        permit: StreamPermit,
        operation: OperationContext,
    ) -> MediaResult<HostQuiescent> {
        self.stream_health(Some(&operation))?;
        let seen = self.session.as_ref().unwrap().process.observation.clone();
        {
            let mut seen = seen.lock().unwrap();
            let e = seen.stream.expected(&permit)?;
            if Instant::now() >= e.deadline {
                return Err(invalid("流许可已超过准备窗口"));
            }
            let e = seen.stream.expected.as_mut().unwrap();
            if !e.draining {
                e.draining = true;
                e.deadline = Instant::now() + Duration::from_secs(40);
            }
        }
        let result = self.exchange(&permit, "drain_arm", Some(&operation), 10)?;
        if result["status"] != "joined_and_armed" || !result["error"].is_null() {
            return Err(invalid("旧主机流尚未完成join"));
        }
        // stdout和pipe是独立通道：等到同一串号的slot移除观察，不能靠回复抢跑。
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            self.stream_health(Some(&operation))?;
            if seen.lock().unwrap().stream.expected(&permit)?.joined {
                break;
            }
            if Instant::now() >= deadline {
                return Err(invalid("缺少旧主机流join观察"));
            }
            self.shared.wake.wait(Duration::from_millis(25));
        }
        let selected = seen
            .lock()
            .unwrap()
            .stream
            .expected(&permit)?
            .display_id
            .clone();
        let Some(selected) = selected else {
            return Ok(HostQuiescent::after_join(permit));
        };
        let display = self.activate_display(&selected, &operation)?;
        let session = self.session.as_ref().ok_or_else(cancelled)?;
        let mut message = seen
            .lock()
            .unwrap()
            .stream
            .message(&permit, "select_display")?;
        message["display_id"] = json!(display.display_id);
        let result = session
            .process
            .stream_command(&message, Duration::from_secs(5), || {
                self.stream_health(Some(&operation))
            })?;
        if result["status"] != "display_selected" || !result["error"].is_null() {
            return Err(invalid("采集组件未切换到指定显示器"));
        }
        Ok(HostQuiescent::after_display_change(permit, display))
    }
    fn abort_stream(&mut self, permit: StreamPermit) -> MediaResult<bool> {
        let result = self.exchange(&permit, "abort", None, 5)?;
        let seen = self.session.as_ref().unwrap().process.observation.clone();
        let mut seen = seen.lock().unwrap();
        let e = seen.stream.expected(&permit)?;
        let usable = result["status"] == "aborted"
            && result["error"].is_null()
            && !e.draining
            && !e.disconnected
            && !e.joined;
        if usable {
            seen.stream.expected = None;
        }
        Ok(usable)
    }
    fn finish_stream(&mut self, permit: StreamPermit) -> MediaResult<()> {
        let seen = self
            .session
            .as_ref()
            .ok_or_else(cancelled)?
            .process
            .observation
            .clone();
        {
            let seen = seen.lock().unwrap();
            let observed = seen
                .stream
                .observe(&permit)?
                .ok_or_else(|| invalid("缺少新主机编码回执"))?;
            if !seen.modes.matches_receipt(&observed.host)
                || !observed
                    .host
                    .matches_requested(&seen.stream.expected(&permit)?.options)
            {
                return Err(invalid("新主机回执尚未符合实际请求"));
            }
        }
        let result = self.exchange(&permit, "finish", None, 5)?;
        if result["status"] != "finished" || !result["error"].is_null() {
            return Err(invalid("主机未确认流切换完成"));
        }
        self.stream_health(None)?;
        let mut seen = seen.lock().unwrap();
        seen.stream
            .observe(&permit)?
            .ok_or_else(|| invalid("完成前新主机流已失效"))?;
        seen.stream.expected = None;
        Ok(())
    }
}

#[cfg(test)]
#[path = "../../../../tests/media/windows-host/stream_change.rs"]
mod tests;
