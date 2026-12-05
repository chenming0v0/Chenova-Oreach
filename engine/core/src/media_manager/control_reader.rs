// SPDX-License-Identifier: AGPL-3.0-only
use super::{control::ControlMessage, failure, state::Auth};
use oreach_media_api::*;
use std::sync::{mpsc::SyncSender, Arc};
pub(crate) fn read(
    auth: Arc<Auth>,
    messages: SyncSender<MediaResult<PairingMessage>>,
    streams: SyncSender<super::stream_wire::Envelope>,
) {
    while !auth.guard.is_cancelled() {
        let (message, raw) = match auth.wire.receive() {
            Err(error) if error.code == MediaErrorCode::Timeout => continue,
            Err(error) => {
                let _ = messages.try_send(Err(error));
                auth.guard.cancel();
                break;
            }
            Ok(received) => received,
        };
        match message {
            ControlMessage::Offer(offer) => {
                if auth.role != MediaRole::Client
                    || offer.validate_for(auth.lease.descriptor()).is_err()
                {
                    let _ = messages.try_send(Err(failure(
                        MediaErrorCode::Unauthorized,
                        MediaStage::Authorization,
                        "可信通道offer角色或授权不符",
                    )));
                    auth.guard.cancel();
                    break;
                }
                let mut slot = auth.remote_offer.lock().unwrap();
                if slot.is_some() {
                    drop(slot);
                    auth.guard.cancel();
                    break;
                }
                *slot = Some(offer);
            }
            ControlMessage::Heartbeat(heartbeat) => {
                if auth.wire.heartbeat(heartbeat).is_err() {
                    auth.guard.cancel();
                    break;
                }
            }
            ControlMessage::Features(features) => {
                if !auth.receive_features(features) || auth.send_ready_displays().is_err() {
                    auth.guard.cancel();
                    break;
                }
            }
            ControlMessage::Displays(frame) => auth.receive_displays(frame),
            ControlMessage::Stream(message) => {
                // 语义陈旧不撤销当前授权；唯一读者只投递，不执行平台或长等待。
                if message.session_id != auth.lease.descriptor().id
                    || message.generation != auth.lease.descriptor().generation
                    || !message.for_role(auth.role)
                {
                    continue;
                }
                let wire_id = auth
                    .features
                    .lock()
                    .unwrap()
                    .context
                    .as_ref()
                    .map(|c| c.wire_media_id)
                    .or_else(|| {
                        auth.remote_offer
                            .lock()
                            .unwrap()
                            .as_ref()
                            .map(|o| o.media_id)
                    });
                if wire_id != Some(message.wire_media_id) {
                    continue;
                }
                if auth.lease.validate().is_ok()
                    && matches!(message.body, super::stream_wire::Body::ResultAck { .. })
                {
                    if let Some(evidence) = &auth.ack_evidence {
                        evidence.record(&raw);
                    }
                }
                // 有界邮箱满时丢弃扩展帧，由交易截止处理缺失回执，不能堵住保活读者。
                // 重复/陈旧的业务消息不作为帧认证失败去撤销当前有效授权。
                let _ = streams.try_send(message);
            }
            ControlMessage::Pair(message) => {
                if messages.try_send(Ok(message)).is_err() {
                    auth.guard.cancel();
                    break;
                }
            }
        }
    }
    if let Some(evidence) = &auth.ack_evidence {
        evidence.finish_receiving();
    }
}
