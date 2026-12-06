// SPDX-License-Identifier: AGPL-3.0-only
use crate::{host::AndroidHostBackend, native, worker};
use oreach_media_api::*;
use serde_json::{json, Value};
use std::{collections::HashMap, io::Read, num::NonZeroU64, sync::Arc};

#[derive(Default)]
pub(crate) struct StreamChanges {
    entries: HashMap<String, (StreamPrepare, StreamPermit)>,
}
fn invalid(detail: &str) -> MediaError {
    native::error(
        MediaErrorCode::InvalidState,
        MediaStage::Negotiation,
        detail,
    )
}
fn initial(context: &MediaContext) -> Value {
    json!({"schema":"oreach.host-stream.local","version":2,"kind":"initialize",
        "session_id":context.session_id,"generation":context.generation.0.get(),
        "wire_media_id":context.wire_media_id.0.get(),"stream_revision":1})
}
fn command(kind: &str, request: &StreamPrepare, permit: &StreamPermit) -> Value {
    let c = &permit.key.context;
    let mut value = json!({"schema":"oreach.host-stream.local","version":2,"kind":kind,
        "session_id":c.session_id,"generation":c.generation.0.get(),"wire_media_id":c.wire_media_id.0.get(),
        "request_id":permit.key.request_id,"from_stream_revision":request.from_revision,
        "to_stream_revision":permit.key.revision,"permit_id":permit.permit_id,
        "old_session_serial":permit.old_session_serial});
    if kind == "arm" {
        value["options"] = json!(request.options);
    }
    value
}
fn permit_id() -> MediaResult<StreamRequestId> {
    let mut bytes = [0u8; 16];
    std::fs::File::open("/dev/urandom")
        .and_then(|mut f| f.read_exact(&mut bytes))
        .map_err(|_| invalid("无法生成本机流重配许可"))?;
    StreamRequestId::new(bytes.iter().map(|b| format!("{b:02x}")).collect())
}
fn check_operation(operation: &OperationContext) -> MediaResult<()> {
    if operation.cancellation.is_cancelled() {
        Err(native::error(
            MediaErrorCode::Cancelled,
            MediaStage::Negotiation,
            "流切换操作已取消",
        ))
    } else {
        Ok(())
    }
}
fn checked_reply(value: Value, request: &Value, status: Option<&str>) -> MediaResult<Value> {
    let object = value
        .as_object()
        .ok_or_else(|| invalid("原生流回执不是对象"))?;
    let fields = [
        "schema",
        "version",
        "kind",
        "request_id",
        "permit_id",
        "session_serial",
        "status",
        "error",
        "observation",
    ];
    if object.len() != fields.len()
        || fields.iter().any(|field| !object.contains_key(*field))
        || value["schema"] != "oreach.host-stream.local"
        || value["version"] != 2
        || value["kind"] != request["kind"]
        || value["request_id"] != request["request_id"]
        || value["permit_id"] != request["permit_id"]
        || !value["error"].is_null()
        || status.is_some_and(|s| value["status"] != s)
        || value["session_serial"].as_u64().is_none()
    {
        return Err(invalid("原生流回执与当前操作不匹配"));
    }
    Ok(value)
}
impl AndroidHostBackend {
    fn stream_handle(&self, key: &StreamKey) -> MediaResult<u64> {
        self.inner.stream_handle(&key.context)
    }
    fn stream_request(&self, permit: &StreamPermit) -> MediaResult<StreamPrepare> {
        let entries = self.inner.streams.lock().unwrap();
        let id = permit
            .key
            .request_id
            .as_ref()
            .ok_or_else(|| invalid("切换缺少请求身份"))?;
        entries
            .entries
            .get(id.as_str())
            .filter(|(_, saved)| saved == permit)
            .map(|(request, _)| request.clone())
            .ok_or_else(|| invalid("旧流重配许可"))
    }
}
impl HostStreamControl for AndroidHostBackend {
    fn supported(&self) -> bool {
        native::stream_command_symbol().is_some()
    }
    fn supports_live_bitrate(&self) -> bool {
        self.supported()
    }
    fn set_live_bitrate(
        &self,
        lease: Arc<SessionLease>,
        key: StreamKey,
        budget: u32,
    ) -> MediaFuture<'_, Option<u32>> {
        let this = self.clone();
        worker::run(move || {
            key.context.validate_for(&lease)?;
            let _control = this.inner.control.lock().unwrap();
            let handle = this.stream_handle(&key)?;
            let q = json!({"schema":"oreach.host-stream.local","version":2,"kind":"set_bitrate",
                "session_id":key.context.session_id,"generation":key.context.generation,"wire_media_id":key.context.wire_media_id,
                "request_id":key.request_id,"stream_revision":key.revision,"budget_kbps":budget});
            let reply = match native::stream_command(handle, &q) {
                Err(e)
                    if matches!(
                        e.code,
                        MediaErrorCode::Unsupported | MediaErrorCode::InvalidInput
                    ) =>
                {
                    return Ok(None)
                }
                result => checked_reply(result?, &q, Some("applied"))?,
            };
            lease.validate()?;
            let target = reply["observation"]["encoder_kbps"]
                .as_u64()
                .and_then(|v| u32::try_from(v).ok())
                .filter(|v| *v > 0)
                .ok_or_else(|| invalid("编码器未返回接受的目标码率"))?;
            Ok(Some(target))
        })
    }
    fn prepare(
        &self,
        lease: Arc<SessionLease>,
        request: StreamPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, StreamPermit> {
        let this = self.clone();
        worker::run(move || {
            request.key.context.validate_for(&lease)?;
            request.options.validate()?;
            check_operation(&operation)?;
            let id = request
                .key
                .request_id
                .as_ref()
                .ok_or_else(|| invalid("切换缺少请求身份"))?;
            if request.key.revision <= request.from_revision {
                return Err(invalid("新流代次没有推进"));
            }
            let _control = this.inner.control.lock().unwrap();
            let handle = this.stream_handle(&request.key)?;
            {
                let streams = this.inner.streams.lock().unwrap();
                if let Some((saved, permit)) = streams.entries.get(id.as_str()) {
                    return if saved == &request {
                        Ok(permit.clone())
                    } else {
                        Err(invalid("同请求编号内容冲突"))
                    };
                }
                if streams.entries.len() >= STREAM_CHANGE_MAX_REQUESTS {
                    return Err(invalid("本次批准切换次数已达上限"));
                }
            }
            let probe = initial(&request.key.context);
            let value = checked_reply(
                native::stream_command(handle, &probe)?,
                &probe,
                Some("pending"),
            )?;
            let serial = NonZeroU64::new(value["session_serial"].as_u64().unwrap())
                .ok_or_else(|| invalid("尚无实际host session"))?;
            let permit = StreamPermit {
                key: request.key.clone(),
                permit_id: permit_id()?,
                old_session_serial: serial,
            };
            let q = command("arm", &request, &permit);
            checked_reply(native::stream_command(handle, &q)?, &q, Some("prepared"))?;
            this.inner
                .streams
                .lock()
                .unwrap()
                .entries
                .insert(id.to_string(), (request.clone(), permit.clone()));
            if let Err(error) = check_operation(&operation).and_then(|_| lease.validate()) {
                let _ = native::stream_command(handle, &command("abort", &request, &permit));
                return Err(error);
            }
            this.stream_handle(&permit.key)?;
            Ok(permit)
        })
    }
    fn drain_and_arm(
        &self,
        permit: StreamPermit,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostQuiescent> {
        let this = self.clone();
        worker::run(move || {
            check_operation(&operation)?;
            let _control = this.inner.control.lock().unwrap();
            let handle = this.stream_handle(&permit.key)?;
            let request = this.stream_request(&permit)?;
            let q = command("drain_arm", &request, &permit);
            let result = checked_reply(
                native::stream_command(handle, &q)?,
                &q,
                Some("joined_and_armed"),
            )?;
            if result["session_serial"].as_u64() != Some(permit.old_session_serial.get()) {
                return Err(invalid("旧host session回收身份不匹配"));
            }
            check_operation(&operation)?;
            this.stream_handle(&permit.key)?;
            Ok(HostQuiescent::after_join(permit))
        })
    }
    fn observe(&self, permit: &StreamPermit) -> MediaResult<Option<HostStreamObservation>> {
        let _control = self.inner.control.lock().unwrap();
        let handle = self.stream_handle(&permit.key)?;
        let request = self.stream_request(permit)?;
        let q = command("query", &request, permit);
        let result = checked_reply(native::stream_command(handle, &q)?, &q, Some("pending"))?;
        self.stream_handle(&permit.key)?;
        if result["observation"].is_null() {
            return Ok(None);
        }
        let host: HostStreamReceiptV2 = serde_json::from_value(result["observation"].clone())
            .map_err(|_| invalid("编码输出回执不符合v2合同"))?;
        if host.source != HostStreamSourceV2::MediacodecOutputFormat
            || host.session_serial <= permit.old_session_serial
            || result["session_serial"].as_u64() != Some(host.session_serial.get())
        {
            return Err(invalid("编码输出属于旧流"));
        }
        Ok(Some(HostStreamObservation {
            permit: permit.clone(),
            host,
        }))
    }
    fn abort_prepare(&self, permit: StreamPermit) -> MediaFuture<'_, bool> {
        let this = self.clone();
        worker::run(move || {
            let _control = this.inner.control.lock().unwrap();
            let handle = this.stream_handle(&permit.key)?;
            let q = command("abort", &this.stream_request(&permit)?, &permit);
            checked_reply(native::stream_command(handle, &q)?, &q, Some("aborted"))?;
            this.stream_handle(&permit.key)?;
            Ok(true)
        })
    }
    fn finish(&self, permit: StreamPermit) -> MediaFuture<'_, ()> {
        let this = self.clone();
        worker::run(move || {
            let _control = this.inner.control.lock().unwrap();
            let handle = this.stream_handle(&permit.key)?;
            let q = command("finish", &this.stream_request(&permit)?, &permit);
            checked_reply(native::stream_command(handle, &q)?, &q, Some("finished"))?;
            this.stream_handle(&permit.key)?;
            Ok(())
        })
    }
}
