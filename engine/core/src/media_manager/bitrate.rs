// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    failure,
    state::{MediaManager, Running},
    stream_wire::{Body, Envelope},
};
use oreach_media_api::*;
use serde::{Deserialize, Serialize};
use std::{
    sync::Arc,
    time::{Duration, Instant},
};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case", deny_unknown_fields)]
pub(crate) enum BitrateResult {
    Pending,
    Applied { encoder_kbps: u32 },
    Unsupported,
    Failed { detail: String },
}
#[derive(Clone, Serialize)]
pub(crate) struct LiveBitrate {
    request_id: StreamRequestId,
    stream_revision: StreamRevision,
    budget_kbps: u32,
    #[serde(flatten)]
    result: BitrateResult,
    #[serde(skip)]
    deadline: Instant,
}
impl LiveBitrate {
    pub fn pending(&self) -> bool {
        self.result == BitrateResult::Pending && Instant::now() < self.deadline
    }
}
fn invalid(detail: &str) -> MediaError {
    failure(MediaErrorCode::InvalidState, MediaStage::Request, detail)
}
impl MediaManager {
    pub(crate) fn set_bitrate(&self, request: StreamChangeRequestV2) -> MediaResult<LiveBitrate> {
        let run = self.stream_target(&request.session_id, &request.target)?;
        run.auth.lease.validate()?;
        let supported = run.supports_live_bitrate();
        let mut state = run.state.lock().unwrap();
        let stream = &state.stream;
        if run.role != MediaRole::Client
            || !matches!(
                state.snapshot.phase,
                MediaPhase::Streaming | MediaPhase::WaitingForFrame
            )
            || state.stop.is_some()
            || stream.key.revision != request.expected_stream_revision
            || stream.active.is_some()
        {
            return Err(invalid("当前流已变化"));
        }
        let mut options = stream
            .options
            .clone()
            .ok_or_else(|| invalid("当前流缺少启动参数"))?;
        let budget = request.options.bitrate_kbps;
        options.bitrate_kbps = budget;
        if options != request.options || !(2000..=500000).contains(&budget) {
            return Err(invalid("实时码率请求只能修改网络码率"));
        }
        if let Some(previous) = &stream.bitrate {
            if previous.request_id == request.request_id {
                if previous.stream_revision != stream.key.revision || previous.budget_kbps != budget
                {
                    return Err(invalid("码率请求内容冲突"));
                }
                return Ok(previous.clone());
            }
            if previous.pending() {
                return Err(invalid("上一笔码率调整仍在处理"));
            }
        }
        let entry = LiveBitrate {
            request_id: request.request_id.clone(),
            stream_revision: stream.key.revision,
            budget_kbps: budget,
            result: if supported {
                BitrateResult::Pending
            } else {
                BitrateResult::Unsupported
            },
            deadline: Instant::now() + Duration::from_secs(5),
        };
        if supported {
            if state.stream.replay.len() >= 16 {
                return Err(invalid("媒体控制队列已满"));
            }
            state.stream.replay.push_back(Envelope::new(
                &run.context,
                &request,
                entry.stream_revision,
                Body::SetBitrate {
                    budget_kbps: budget,
                },
            ));
        }
        state.stream.bitrate = Some(entry.clone());
        Ok(entry)
    }

    pub(crate) fn bitrate_status(
        &self,
        request: StreamStatusRequestV2,
    ) -> MediaResult<LiveBitrate> {
        let run = self.stream_target(&request.session_id, &request.target)?;
        run.auth.lease.validate()?;
        let mut state = run.state.lock().unwrap();
        let revision = state.stream.key.revision;
        let entry = state
            .stream
            .bitrate
            .as_mut()
            .filter(|b| {
                Some(&b.request_id) == request.request_id.as_ref() && b.stream_revision == revision
            })
            .ok_or_else(|| invalid("码率请求已过期"))?;
        if entry.result == BitrateResult::Pending && !entry.pending() {
            entry.result = BitrateResult::Failed {
                detail: "等待编码器确认码率超时".into(),
            };
        }
        Ok(entry.clone())
    }
}

pub(crate) async fn incoming(run: &Arc<Running>, mut frame: Envelope) {
    if !frame.matches(&run.context)
        || !frame.for_role(run.role)
        || !run.supports_live_bitrate()
        || run.auth.lease.validate().is_err()
        || run.signal.is_cancelled()
    {
        return;
    }
    let revision = frame.from_stream_revision;
    match frame.body {
        Body::SetBitrate { budget_kbps } => {
            let active = {
                let s = run.state.lock().unwrap();
                // HostActive 通知可能晚于客户端的首帧等待，原生端按实际编码会话核验代次。
                s.stop.is_none()
                    && s.stream.active.is_none()
                    && s.stream.key.revision == revision
                    && s.route.as_ref().is_some_and(|r| r.validate().is_ok())
            };
            let result = if !active || !(2000..=500000).contains(&budget_kbps) {
                BitrateResult::Failed {
                    detail: "被控端当前流已变化或码率越界".into(),
                }
            } else if let Some(host) = &run.stream_adapters.host {
                let key = StreamKey {
                    context: run.context.clone(),
                    request_id: Some(frame.request_id.clone()),
                    revision,
                };
                match host
                    .set_live_bitrate(run.auth.lease.clone(), key, budget_kbps)
                    .await
                {
                    Ok(Some(encoder_kbps)) if encoder_kbps > 0 => {
                        if let Some(route) = &run.state.lock().unwrap().route {
                            route.set_video_bitrate(encoder_kbps);
                        }
                        BitrateResult::Applied { encoder_kbps }
                    }
                    Ok(None) => BitrateResult::Unsupported,
                    Ok(_) => BitrateResult::Failed {
                        detail: "编码器返回了无效的目标码率".into(),
                    },
                    Err(e) => BitrateResult::Failed { detail: e.detail },
                }
            } else {
                BitrateResult::Unsupported
            };
            frame.body = Body::BitrateReply {
                budget_kbps,
                result,
            };
            let mut state = run.state.lock().unwrap();
            if state.stop.is_none() && state.stream.replay.len() < 16 {
                state.stream.replay.push_back(frame);
            }
        }
        Body::BitrateReply {
            budget_kbps,
            result,
        } => {
            let mut state = run.state.lock().unwrap();
            if state.stop.is_some() || state.stream.key.revision != revision {
                return;
            }
            let Some(entry) = state.stream.bitrate.as_mut() else {
                return;
            };
            if entry.request_id != frame.request_id
                || entry.stream_revision != revision
                || entry.budget_kbps != budget_kbps
                || !entry.pending()
                || matches!(
                    result,
                    BitrateResult::Pending | BitrateResult::Applied { encoder_kbps: 0 }
                )
            {
                return;
            }
            let encoder_target = match result {
                BitrateResult::Applied { encoder_kbps } => Some(encoder_kbps),
                _ => None,
            };
            entry.result = result;
            if let Some(kbps) = encoder_target {
                if let Some(route) = &state.route {
                    route.set_video_bitrate(kbps);
                }
                if let Some(o) = state.stream.options.as_mut() {
                    o.bitrate_kbps = budget_kbps;
                }
            }
        }
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::super::{control::ControlMessage, stream_wire};
    use super::*;
    use serde_json::json;

    #[test]
    fn live_budget_uses_the_same_stream_revision_in_both_directions() {
        let id = "a".repeat(32);
        let mut frame = json!({"schema":"oreach.stream-control", "version":2, "session_id":"session", "generation":1,
            "wire_media_id":2, "request_id":id, "from_stream_revision":1, "to_stream_revision":1,
            "body":{"kind":"set_bitrate", "budget_kbps":2000}});
        for (body, role) in [
            (frame["body"].clone(), MediaRole::Host),
            (
                json!({"kind":"bitrate_reply", "budget_kbps":2000, "result":{"status":"applied", "encoder_kbps":1400}}),
                MediaRole::Client,
            ),
        ] {
            frame["body"] = body;
            let bytes = serde_json::to_vec(&frame).unwrap();
            let ControlMessage::Stream(decoded) =
                stream_wire::decode(&bytes, StreamControlProfile::StreamV2).unwrap()
            else {
                panic!()
            };
            assert!(decoded.for_role(role));
            assert_eq!(decoded.from_stream_revision, decoded.to_stream_revision);
            let mut wrong = frame.clone();
            wrong["to_stream_revision"] = json!(2);
            assert!(stream_wire::decode(
                &serde_json::to_vec(&wrong).unwrap(),
                StreamControlProfile::StreamV2
            )
            .is_err());
            assert!(stream_wire::decode(&bytes, StreamControlProfile::Legacy).is_err());
        }
        let receipt = LiveBitrate {
            request_id: StreamRequestId::new(id.clone()).unwrap(),
            stream_revision: StreamRevision::MIN,
            budget_kbps: 2000,
            result: BitrateResult::Applied { encoder_kbps: 1400 },
            deadline: Instant::now(),
        };
        assert_eq!(
            serde_json::to_value(receipt).unwrap(),
            json!({"request_id":id,"stream_revision":1,"budget_kbps":2000,"status":"applied","encoder_kbps":1400})
        );
    }
}
