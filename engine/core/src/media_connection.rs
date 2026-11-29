// SPDX-License-Identifier: AGPL-3.0-only
use crate::{control_plane::AuthenticatedSessionRef, media::*, Error, Result};
use std::sync::{Arc, Mutex};

pub(crate) type TransportSlot = Arc<Mutex<Option<(String, RouteTransport)>>>;
impl crate::Engine {
    /// 平台装配与控制面使用同一个管理器；返回克隆所有者，保留回收状态。
    pub fn media_manager(&self) -> Result<MediaManager> {
        self.media_manager
            .lock()
            .map_err(|_| Error::io())?
            .clone()
            .ok_or_else(|| Error::new("unsupported", "平台尚未装配媒体管理器"))
    }
    /// 一次性交出已批准连接的媒体读者；route_id必须来自当前媒体连接结果。
    /// client先等待received_offer，再take incoming；host可立即take。
    pub fn take_media_transport(&self, route_id: &str) -> Result<RouteTransport> {
        let reference = self.authenticated_session()?;
        if reference.grant() != "media_session" || reference.route_id() != route_id {
            return Err(Error::new("permission_denied", "当前连接不是此媒体授权"));
        }
        let mut slot = self.media_transport.lock().map_err(|_| Error::io())?;
        let (id, route) = slot
            .as_ref()
            .ok_or_else(|| Error::new("invalid_state", "媒体读者尚未就绪或已交接"))?;
        if id != route_id {
            return Err(Error::new("permission_denied", "媒体读者与线路不匹配"));
        }
        route.lease.validate().map_err(request_error)?;
        Ok(slot.take().expect("已检查媒体读者").1)
    }
}

pub(crate) fn install(
    direct: ornova::DirectSession,
    reference: &AuthenticatedSessionRef,
    initiator: bool,
    manager: &MediaManager,
    slot: &TransportSlot,
) -> Result<Arc<oreach_media_api::SessionLease>> {
    let approved = ApprovedMedia::from_control_plane(direct, reference.clone(), initiator)
        .map_err(request_error)?;
    let route = manager.authorize(approved).map_err(request_error)?;
    let lease = route.lease.clone();
    *slot.lock().map_err(|_| Error::io())? = Some((reference.route_id().into(), route));
    Ok(lease)
}

pub(crate) fn clear(slot: &TransportSlot, route_id: &str) {
    let mut slot = slot.lock().unwrap_or_else(|e| e.into_inner());
    if slot.as_ref().is_some_and(|(id, _)| id == route_id) {
        slot.take();
    }
}
