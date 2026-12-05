// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    protocol::Heartbeat,
    session::{media_error, Session},
    wire::Reader,
};
use oreach_media_api::*;
use std::{
    sync::{Arc, Mutex},
    time::Duration,
};

pub(crate) struct Control {
    pub session: Arc<Session>,
    reader: Mutex<Reader>,
}
impl Control {
    pub(crate) fn new(session: Arc<Session>, reader: Reader) -> Self {
        Self {
            session,
            reader: Mutex::new(reader),
        }
    }
    pub(crate) fn send(&self, value: &impl serde::Serialize) -> MediaResult<()> {
        self.session.check().map_err(media_error)?;
        self.session.channel.send(value).map_err(|error| {
            self.session.fail_at(&error, "control_send_failed");
            media_error(error)
        })
    }
    pub(crate) fn receive(&self) -> MediaResult<zeroize::Zeroizing<Vec<u8>>> {
        self.session.check().map_err(media_error)?;
        self.reader
            .lock()
            .unwrap()
            .frame(Duration::from_millis(100))
            .map_err(|error| {
                if error.code != "timeout" {
                    self.session.fail_at(&error, "control_receive_failed");
                }
                media_error(error)
            })
    }
    pub(crate) fn heartbeat(&self, heartbeat: Heartbeat) -> MediaResult<()> {
        self.session
            .receive_heartbeat(heartbeat)
            .map_err(media_error)
    }
}
