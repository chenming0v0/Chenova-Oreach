// SPDX-License-Identifier: AGPL-3.0-only
use super::{control::ControlMessage, failure, state::Auth};
use oreach_media_api::*;
use std::sync::{mpsc::SyncSender, Arc};
pub(crate) fn read(auth: Arc<Auth>, messages: SyncSender<MediaResult<PairingMessage>>) {
    while !auth.guard.is_cancelled() {
        let result = auth.wire.receive();
        match result {
            Err(error) if error.code == MediaErrorCode::Timeout => continue,
            Err(error) => {
                let _ = messages.try_send(Err(error));
                auth.guard.cancel();
                break;
            }
            Ok(ControlMessage::Offer(offer)) => {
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
            Ok(ControlMessage::Heartbeat(heartbeat)) => {
                if auth.wire.heartbeat(heartbeat).is_err() {
                    auth.guard.cancel();
                    break;
                }
            }
            Ok(ControlMessage::Pair(message)) => {
                if messages.try_send(Ok(message)).is_err() {
                    auth.guard.cancel();
                    break;
                }
            }
        }
    }
}
