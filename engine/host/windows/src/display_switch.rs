// SPDX-License-Identifier: AGPL-3.0-only
use crate::{display, error::fail, worker::Worker};
use oreach_media_api::*;

/// 由平台装配提供受信任的管理员 helper 和会话所有权校验。
pub trait SuperScreenController: Send + Sync {
    fn available(&self, lease: &SessionLease) -> bool;
    fn active(&self, lease: &SessionLease, display_id: &str) -> bool;
    fn enter(&self, lease: &SessionLease, operation: &OperationContext) -> MediaResult<String>;
    fn exit(&self, lease: &SessionLease) -> MediaResult<()>;
}

impl Worker {
    pub(super) fn validate_display_change(&self, selected: &str) -> MediaResult<()> {
        let session = self.session.as_ref().ok_or_else(crate::error::cancelled)?;
        let valid = if selected == SUPER_SCREEN_ID {
            !session.super_screen
                && self
                    .shared
                    .super_screen
                    .lock()
                    .unwrap()
                    .as_ref()
                    .is_some_and(|controller| controller.available(&session.request.lease))
        } else if session.super_screen {
            session
                .original_displays
                .iter()
                .any(|display| display.display_id == selected)
        } else {
            selected != session.request.options.display_id && display::select(selected).is_ok()
        };
        if !valid {
            return Err(fail(
                MediaErrorCode::Unsupported,
                MediaStage::HostPrepare,
                "所选显示器或超级屏当前不可用",
            ));
        }
        Ok(())
    }

    pub(super) fn activate_display(
        &mut self,
        selected: &str,
        operation: &OperationContext,
    ) -> MediaResult<DisplayInfo> {
        let session = self.session.as_mut().ok_or_else(crate::error::cancelled)?;
        let controller = self.shared.super_screen.lock().unwrap().clone();
        let resolved = if selected == SUPER_SCREEN_ID {
            let controller = controller.ok_or_else(crate::error::cancelled)?;
            session.original_displays = display::enumerate_displays()?
                .into_iter()
                .map(|display| display.info)
                .collect();
            // 即使 helper 启动失败，也让媒体的统一停止路径重试恢复。
            session.super_screen = true;
            controller.enter(&session.request.lease, operation)?
        } else {
            if session.super_screen {
                controller
                    .ok_or_else(crate::error::cancelled)?
                    .exit(&session.request.lease)?;
                session.super_screen = false;
            }
            selected.to_owned()
        };
        let display = display::select(&resolved)?.info;
        session.request.options.display_id = resolved;
        Ok(display)
    }

    pub(super) fn restore_super_screen(&mut self) -> MediaResult<()> {
        if let Some(session) = self.session.as_mut().filter(|session| session.super_screen) {
            let controller = self
                .shared
                .super_screen
                .lock()
                .unwrap()
                .clone()
                .ok_or_else(crate::error::cancelled)?;
            controller.exit(&session.request.lease)?;
            session.super_screen = false;
        }
        Ok(())
    }
}
