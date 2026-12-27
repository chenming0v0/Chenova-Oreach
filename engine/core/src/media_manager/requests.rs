// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::{MediaManager, StartSpec},
};
use oreach_media_api::*;
use serde::{de::DeserializeOwned, Serialize};
use std::sync::atomic::Ordering;

#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct DisplayChange {
    stream: StreamChangeRequestV2,
    display_id: String,
}
impl MediaManager {
    /// Android 在会话建立后才申请本次录屏授权。这里只判断能否发码和接入会话，
    /// media.host.prepare 仍须通过实际可用性和采集凭据检查。
    pub(crate) fn can_negotiate_host(&self) -> bool {
        let host = self.inner.adapters.lock().unwrap().host.clone();
        host.is_some_and(|host| host_can_negotiate(&host.capabilities()))
    }

    pub fn request(&self, operation: &str, payload: &str) -> MediaResult<String> {
        if payload.len() > MAX_CONTROL_BYTES {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "媒体请求超过64KiB",
            ));
        }
        if self.inner.closed.load(Ordering::Acquire)
            && !matches!(
                operation,
                "media.snapshot"
                    | "media.events"
                    | "media.stop"
                    | "media.cancel"
                    | "media.stream.status"
                    | "media.stream.change"
            )
        {
            return Err(failure(
                MediaErrorCode::InvalidState,
                MediaStage::Request,
                "媒体管理器已关闭",
            ));
        }
        match operation {
            "media.bitrate.capability" => {
                let request: StreamStatusRequestV2 = parse(payload)?;
                request.validate()?;
                json(
                    self.stream_target(&request.session_id, &request.target)?
                        .supports_live_bitrate(),
                )
            }
            "media.bitrate.set" => {
                let request: StreamChangeRequestV2 = parse(payload)?;
                request.validate()?;
                json(self.set_bitrate(request)?)
            }
            "media.bitrate.status" => {
                let request: StreamStatusRequestV2 = parse(payload)?;
                request.validate()?;
                json(self.bitrate_status(request)?)
            }
            "media.stream.change" => {
                let request: StreamChangeRequestV2 = parse(payload)?;
                request.validate()?;
                json(self.request_stream_change(request, None)?)
            }
            "media.display.change" => {
                let request: DisplayChange = parse(payload)?;
                request.stream.validate()?;
                json(self.request_stream_change(request.stream, Some(request.display_id))?)
            }
            "media.display.list" => {
                let request: StreamStatusRequestV2 = parse(payload)?;
                request.validate()?;
                json(
                    self.stream_target(&request.session_id, &request.target)?
                        .peer_displays(),
                )
            }
            "media.stream.status" => {
                let request: StreamStatusRequestV2 = parse(payload)?;
                request.validate()?;
                json(self.stream_status(request)?)
            }
            "media.capabilities" => {
                let _: VersionRequest = parse(payload)?;
                json(self.capabilities())
            }
            "media.host.prepare" => {
                let r: HostPrepareRequest = parse(payload)?;
                r.options.validate()?;
                let auth = self.lease(&r.session_id, r.generation)?;
                let a = self.inner.adapters.lock().unwrap().clone();
                let caps = a.host.as_ref().ok_or_else(unsupported)?.capabilities();
                available(&caps)?;
                if a.route.is_none() || !a.route_kinds.contains(&auth.kind) {
                    return Err(unsupported());
                }
                let hold = r
                    .options
                    .capture_id
                    .map(|id| self.inner.platform.capture(id))
                    .transpose()?;
                json(self.begin(auth, StartSpec::Host(r.options), hold)?)
            }
            "media.client.start" => {
                let r: ClientStartRequest = parse(payload)?;
                let auth = self.lease(&r.session_id, r.generation)?;
                r.validate_for(&auth.lease)?;
                if auth.remote_offer.lock().unwrap().as_ref() != Some(&r.offer) {
                    return Err(failure(
                        MediaErrorCode::Unauthorized,
                        MediaStage::Authorization,
                        "启动offer必须完整匹配可信媒体通道收到的host offer",
                    ));
                }
                let a = self.inner.adapters.lock().unwrap().clone();
                let caps = a
                    .client
                    .as_ref()
                    .ok_or_else(unsupported)?
                    .capabilities_for_size(r.options.width, r.options.height);
                available(&caps)?;
                if a.route.is_none() || !a.route_kinds.contains(&auth.kind) {
                    return Err(unsupported());
                }
                if !caps.codecs.iter().any(|c| {
                    c.codec == r.options.codec
                        && c.bit_depths.contains(&r.options.bit_depth)
                        && (!r.options.hdr || c.hdr)
                        && r.options.width <= c.max_width
                        && r.options.height <= c.max_height
                        && r.options.fps <= c.max_fps
                }) {
                    return Err(failure(
                        MediaErrorCode::DecoderUnavailable,
                        MediaStage::Decode,
                        "本机解码能力不支持请求配置",
                    ));
                }
                let hold = self.inner.platform.surface(r.surface_id)?;
                json(self.begin(auth, StartSpec::Client(Box::new(r)), Some(hold))?)
            }
            "media.input" => {
                let r: InputBatchRequest = parse(payload)?;
                r.validate()?;
                let run = self.target(r.media_id, r.generation)?;
                let _input = run.io_gate.lock().unwrap();
                run.auth.lease.validate()?;
                {
                    let s = run.state.lock().unwrap();
                    if (s.stream.input_paused
                        && !r
                            .events
                            .iter()
                            .all(|e| matches!(e, InputEvent::ReleaseAll {})))
                        || run.role != MediaRole::Client
                        || !matches!(
                            s.snapshot.phase,
                            MediaPhase::Streaming | MediaPhase::WaitingForFrame
                        )
                    {
                        return Err(failure(
                            MediaErrorCode::InvalidState,
                            MediaStage::Input,
                            "当前会话不接受输入",
                        ));
                    }
                    s.route.as_ref().ok_or_else(unsupported)?.validate()?;
                    s.hold.as_ref().ok_or_else(unsupported)?.validate()?;
                }
                let accepted = run
                    .adapters
                    .client
                    .as_ref()
                    .ok_or_else(unsupported)?
                    .input(&r)?;
                if accepted.accepted_count != r.events.len() as u32 {
                    return Err(failure(
                        MediaErrorCode::Internal,
                        MediaStage::Input,
                        "后端违反整批输入接受合同",
                    ));
                }
                json(accepted)
            }
            "media.snapshot" => {
                let r: MediaTarget = parse(payload)?;
                json(
                    self.target(r.media_id, r.generation)?
                        .state
                        .lock()
                        .unwrap()
                        .snapshot
                        .clone(),
                )
            }
            "media.events" => {
                let r: EventsRequest = parse(payload)?;
                json(self.inner.events.lock().unwrap().read(r)?)
            }
            "media.stop" => {
                let r: MediaTarget = parse(payload)?;
                json(
                    self.target(r.media_id, r.generation)?
                        .request_stop(StopReason::User)?,
                )
            }
            "media.cancel" => {
                let r: CancelRequest = parse(payload)?;
                let runs: Vec<_> = self
                    .inner
                    .sessions
                    .lock()
                    .unwrap()
                    .values()
                    .cloned()
                    .collect();
                for run in runs {
                    let op = run
                        .state
                        .lock()
                        .unwrap()
                        .operations
                        .get(&r.operation_id)
                        .cloned();
                    if let Some(op) = op {
                        if op.state == OperationState::Pending {
                            run.request_stop(StopReason::Cancelled)?;
                        }
                        return json(OperationReceipt {
                            schema_version: SchemaVersion,
                            operation_id: op.operation_id,
                            media_id: op.media_id,
                            generation: op.generation,
                            state: op.state,
                        });
                    }
                }
                Err(failure(
                    MediaErrorCode::StaleHandle,
                    MediaStage::Request,
                    "操作不存在",
                ))
            }
            _ => Err(unsupported()),
        }
    }
}
fn parse<T: DeserializeOwned>(payload: &str) -> MediaResult<T> {
    serde_json::from_str(payload).map_err(|_| {
        failure(
            MediaErrorCode::InvalidInput,
            MediaStage::Request,
            "媒体请求字段或版本无效",
        )
    })
}
fn json(value: impl Serialize) -> MediaResult<String> {
    serde_json::to_string(&value).map_err(|_| {
        failure(
            MediaErrorCode::Internal,
            MediaStage::Request,
            "媒体响应序列化失败",
        )
    })
}
fn unsupported() -> MediaError {
    failure(
        MediaErrorCode::Unsupported,
        MediaStage::Request,
        "媒体适配器或请求未装配",
    )
}
fn host_can_negotiate(caps: &RoleCapabilities) -> bool {
    if !caps.compiled {
        return false;
    }
    if caps.available {
        return true;
    }
    if !caps.reason.as_ref().is_some_and(|reason| {
        reason.code == MediaErrorCode::PermissionRequired && reason.stage == MediaStage::Permission
    }) {
        return false;
    }
    let mut waiting_for_projection = false;
    for permission in &caps.permissions {
        match permission.state {
            PermissionState::Granted | PermissionState::NotRequired => (),
            PermissionState::Required if permission.name == "media_projection" => {
                waiting_for_projection = true;
            }
            _ => return false,
        }
    }
    waiting_for_projection
}

fn available(caps: &RoleCapabilities) -> MediaResult<()> {
    if caps.compiled && caps.available {
        Ok(())
    } else {
        Err(caps.reason.clone().unwrap_or_else(unsupported))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::manager::dependencies::unavailable;

    #[test]
    fn host_negotiation_does_not_grant_capture() {
        let mut caps = unavailable();
        caps.compiled = true;
        caps.reason = Some(failure(
            MediaErrorCode::PermissionRequired,
            MediaStage::Permission,
            "等待本次录屏授权",
        ));
        caps.permissions.push(PermissionCapability {
            name: "media_projection".into(),
            state: PermissionState::Required,
        });
        assert!(host_can_negotiate(&caps));
        assert_eq!(
            available(&caps).unwrap_err().code,
            MediaErrorCode::PermissionRequired
        );

        caps.compiled = false;
        assert!(!host_can_negotiate(&caps));
        caps.compiled = true;
        caps.permissions[0].state = PermissionState::Denied;
        assert!(!host_can_negotiate(&caps));
        caps.permissions[0].state = PermissionState::Required;
        caps.permissions.push(PermissionCapability {
            name: "accessibility".into(),
            state: PermissionState::Required,
        });
        assert!(!host_can_negotiate(&caps));
        caps.permissions[1].state = PermissionState::NotRequired;
        assert!(host_can_negotiate(&caps));
        caps.reason = Some(unsupported());
        assert!(!host_can_negotiate(&caps));

        caps.available = true;
        caps.reason = None;
        caps.permissions.clear();
        assert!(host_can_negotiate(&caps));
        assert!(available(&caps).is_ok());
    }
}
