// SPDX-License-Identifier: AGPL-3.0-only
use super::{failure, state::MediaManager};
use oreach_media_api::*;
use std::sync::atomic::Ordering;
impl MediaManager {
    /// 仅取消匹配的认证会话；后台manager负责活动媒体的stop/join，失败保留重试状态。
    pub fn revoke_session(&self, session_id: &str) {
        let auth = self.inner.auth.lock().unwrap().clone();
        let Some(auth) = auth.filter(|a| {
            a.lease.descriptor().id == session_id && !a.retired.load(Ordering::Acquire)
        }) else {
            return;
        };
        auth.guard.cancel();
        auth.wire.cancel();
        let runs: Vec<_> = self
            .inner
            .sessions
            .lock()
            .unwrap()
            .values()
            .filter(|r| r.context.session_id == session_id)
            .cloned()
            .collect();
        for run in runs {
            let _ = run.request_stop(StopReason::TransportLost);
        }
        // 尚未prepare/start时也回收控制读者和已装配的会话dispatcher。
        let manager = self.clone();
        let session_id = session_id.to_owned();
        let mut retiring = self.inner.retiring.lock().unwrap();
        if retiring.as_ref().is_some_and(|j| !j.is_finished()) {
            return;
        }
        if let Some(previous) = retiring.take() {
            let _ = previous.join();
        }
        // 已完成的回收不能重新制造一个 busy 状态。
        if auth.retired.load(Ordering::Acquire) {
            return;
        }
        *retiring = std::thread::Builder::new()
            .name("oreach-media-retire".into())
            .spawn(move || {
                if manager.inner.active.lock().unwrap().is_some() {
                    return Ok(());
                }
                let auth = manager.inner.auth.lock().unwrap().clone();
                if let Some(auth) = auth.filter(|a| a.lease.descriptor().id == session_id) {
                    manager.close_idle(&auth)?;
                }
                Ok(())
            })
            .ok();
    }
    pub(crate) fn finish_retirement(&self) -> MediaResult<()> {
        let mut slot = self.inner.retiring.lock().unwrap();
        if slot.as_ref().is_some_and(|j| !j.is_finished()) {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Stop,
                "媒体授权仍在回收",
            ));
        }
        if let Some(join) = slot.take() {
            join.join().map_err(|_| {
                failure(
                    MediaErrorCode::Internal,
                    MediaStage::Stop,
                    "媒体回收线程异常",
                )
            })??;
        }
        Ok(())
    }
    pub(crate) fn close_idle(&self, auth: &super::state::Auth) -> MediaResult<()> {
        if auth.retired.load(Ordering::Acquire) {
            return Ok(());
        }
        auth.guard.cancel();
        auth.wire.cancel();
        let adapters = self.inner.adapters.lock().unwrap().clone();
        if let Some(close) = adapters.close_transport {
            let runtime = tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
                .map_err(|_| {
                    failure(
                        MediaErrorCode::Io,
                        MediaStage::Stop,
                        "媒体回收运行期创建失败",
                    )
                })?;
            runtime.block_on(close())?;
        }
        auth.close()?;
        auth.retired.store(true, Ordering::Release);
        Ok(())
    }
}
