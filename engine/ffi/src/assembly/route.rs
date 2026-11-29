// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;
use oreach_media_transport::GameStreamProxy;
use std::sync::{Arc, Mutex};
/// host在配置时保留此路由所有者；授权后只转发到真实代理。
#[derive(Default)]
pub(super) struct RouteSlot(pub Mutex<Option<Arc<GameStreamProxy>>>);
impl RouteSlot {
    fn current(&self) -> MediaResult<Arc<GameStreamProxy>> {
        self.0.lock().unwrap().clone().ok_or_else(|| MediaError {
            code: MediaErrorCode::Unauthorized,
            stage: MediaStage::Route,
            detail: "尚未装配已批准的媒体路由".into(),
            retryable: false,
            upstream_code: None,
        })
    }
}
impl GameStreamRoute for RouteSlot {
    fn open(
        &self,
        lease: Arc<SessionLease>,
        request: RouteOpenRequest,
        operation: OperationContext,
    ) -> MediaFuture<'_, Arc<RouteLease>> {
        let proxy = self.current();
        Box::pin(async move { proxy?.open(lease, request, operation).await })
    }
    fn close(&self, route: Arc<RouteLease>) -> MediaFuture<'_, ()> {
        let proxy = self.current();
        Box::pin(async move { proxy?.close(route).await })
    }
}
