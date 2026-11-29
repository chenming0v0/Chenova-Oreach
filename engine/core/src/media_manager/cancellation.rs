// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::Cancellation;
use std::sync::atomic::{AtomicBool, Ordering};
use tokio::sync::Notify;
#[derive(Default)]
pub(crate) struct Signal {
    flag: AtomicBool,
    wake: Notify,
}
impl Cancellation for Signal {
    fn cancel(&self) {
        self.flag.store(true, Ordering::Release);
        self.wake.notify_waiters();
    }
    fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Acquire)
    }
}
impl Signal {
    pub async fn wait(&self) {
        loop {
            let notified = self.wake.notified();
            tokio::pin!(notified);
            notified.as_mut().enable();
            if self.is_cancelled() {
                return;
            }
            notified.await;
        }
    }
}
