// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;
use std::sync::Arc;

/// pin必须保持到后端stop和回调join结束；释放失败时保留对象供重试。
pub trait PlatformHold: Send + Sync {
    fn validate(&self) -> MediaResult<()>;
}
pub trait PlatformAccess: Send + Sync {
    fn surface(&self, id: SurfaceId) -> MediaResult<Box<dyn PlatformHold>>;
    fn capture(&self, id: CaptureId) -> MediaResult<Box<dyn PlatformHold>>;
}
pub type BindRoute = dyn Fn(&MediaContext, Arc<RouteLease>) -> MediaResult<()> + Send + Sync;
/// 由装配层转发到同一个 proxy 的实际路径预算查询；只在后台准备阶段调用。
pub type StreamRouteValidation = dyn Fn(&RouteLease) -> MediaResult<()> + Send + Sync;
pub type StreamRouteEvent = dyn Fn(&StreamKey, MediaChannel, MediaError) + Send + Sync;
pub type RequestIdr = dyn Fn(&MediaContext) -> MediaResult<()> + Send + Sync;
/// WindowsHost的bind_route/pairing_completed通过本机适配闭包接入。
pub struct HostHooks {
    pub bind_route: Arc<BindRoute>,
    pub pairing_completed:
        Arc<dyn Fn(Arc<SessionLease>, PairingMessage) -> MediaFuture<'static, ()> + Send + Sync>,
}
#[derive(Clone, Default)]
pub struct MediaAdapters {
    pub host: Option<Arc<dyn HostBackend>>,
    pub client: Option<Arc<dyn ClientBackend>>,
    pub route: Option<Arc<dyn GameStreamRoute>>,
    /// route.close之后回收认证会话级dispatcher线程；57接GameStreamProxy::shutdown。
    pub close_transport: Option<Arc<dyn Fn() -> MediaFuture<'static, ()> + Send + Sync>>,
    pub host_hooks: Option<Arc<HostHooks>>,
    /// 51的原生client RequestIdr入口；后台控制线程消费，不在平台回调中调用。
    pub request_idr: Option<Arc<RequestIdr>>,
    pub route_kinds: Vec<RouteKind>,
    /// 本机受信配置，host失败后用户可以调整并重新prepare。
    pub host_base_port: Option<u16>,
}
pub(crate) fn unavailable() -> RoleCapabilities {
    RoleCapabilities {
        compiled: false,
        available: false,
        reason: Some(super::failure(
            MediaErrorCode::Unsupported,
            MediaStage::Request,
            "此平台尚未装配媒体适配器",
        )),
        permissions: vec![],
        max_sessions: 0,
        codecs: vec![],
        displays: vec![],
        input: InputCapabilities {
            relative_mouse: false,
            absolute_mouse: false,
            mouse_buttons: false,
            scroll: false,
            raw_keyboard: false,
            text: false,
            touch: false,
            tap: false,
            drag: false,
            global_back: false,
            global_home: false,
            requires_accessibility: false,
        },
        audio: AudioCapabilities {
            playback: false,
            system_capture: false,
            modes: vec![],
            sample_rates: vec![],
        },
    }
}
