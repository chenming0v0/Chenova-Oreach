// SPDX-License-Identifier: AGPL-3.0-only
use crate::*;
use std::{num::NonZeroU64, sync::Arc};

/// 首流 request_id 为空；回调持有创建时的 key，不能读取最新代次替旧回调改标。
#[derive(Clone, Debug, PartialEq)]
pub struct StreamKey {
    pub context: MediaContext,
    pub request_id: Option<StreamRequestId>,
    pub revision: StreamRevision,
}

#[derive(Clone, Debug, PartialEq)]
pub struct StreamPrepare {
    pub key: StreamKey,
    pub from_revision: StreamRevision,
    pub options: StreamOptions,
    pub display_id: Option<String>,
}

pub const SUPER_SCREEN_ID: &str = "super_screen";

#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamDisplayCatalog {
    pub displays: Vec<DisplayInfo>,
    pub active_display: DisplayInfo,
    pub super_screen_available: bool,
    pub super_screen_active: bool,
}

impl StreamDisplayCatalog {
    pub fn allows(&self, id: &str) -> bool {
        if id == SUPER_SCREEN_ID {
            self.super_screen_available && !self.super_screen_active
        } else {
            (self.super_screen_active || self.active_display.display_id != id)
                && self.displays.iter().any(|display| display.display_id == id)
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct StreamPermit {
    pub key: StreamKey,
    pub permit_id: StreamRequestId,
    pub old_session_serial: NonZeroU64,
}

/// 只能由本机 host 适配器在旧线程和输入回收完成后创建；不接收 JSON。
pub struct HostQuiescent {
    permit: StreamPermit,
    display: Option<DisplayInfo>,
}

impl HostQuiescent {
    pub fn after_join(permit: StreamPermit) -> Self {
        Self {
            permit,
            display: None,
        }
    }

    pub fn after_display_change(permit: StreamPermit, display: DisplayInfo) -> Self {
        Self {
            permit,
            display: Some(display),
        }
    }

    pub fn display(&self) -> Option<&DisplayInfo> {
        self.display.as_ref()
    }

    pub fn permit(&self) -> &StreamPermit {
        &self.permit
    }

    pub fn into_permit(self) -> StreamPermit {
        self.permit
    }
}

/// 绑定实际 Arc 身份且不实现 Clone/Deserialize，activate 必须消费此回收证明。
pub struct RouteQuiescent {
    route: Arc<RouteLease>,
    from_revision: StreamRevision,
}

impl RouteQuiescent {
    /// 仅由 route 实现完成旧 epoch 的 join 后调用。
    pub fn after_join(route: Arc<RouteLease>, from_revision: StreamRevision) -> MediaResult<Self> {
        route.validate()?;
        Ok(Self {
            route,
            from_revision,
        })
    }

    pub fn consume_for(
        self,
        route: &Arc<RouteLease>,
        key: &StreamKey,
    ) -> MediaResult<StreamRevision> {
        route.validate()?;
        if !Arc::ptr_eq(&self.route, route)
            || route.descriptor().context != key.context
            || key.revision <= self.from_revision
        {
            return Err(crate::stream_primitives::stream_contract_error(
                "流路由证明不属于当前资源或新代次",
            ));
        }
        Ok(self.from_revision)
    }
}

/// factory 预约号在本机登记，create 成功后只能绑定一个 native owner。
#[derive(Clone, Debug, PartialEq)]
pub struct ObservationTicket {
    key: StreamKey,
    reservation: NonZeroU64,
}

impl ObservationTicket {
    pub fn reserved(key: StreamKey, reservation: NonZeroU64) -> Self {
        Self { key, reservation }
    }

    pub fn key(&self) -> &StreamKey {
        &self.key
    }

    pub fn reservation(&self) -> NonZeroU64 {
        self.reservation
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct HostStreamObservation {
    pub permit: StreamPermit,
    pub host: HostStreamReceiptV2,
}

#[derive(Clone, Debug, PartialEq)]
pub struct DecoderObservation {
    pub ticket: ObservationTicket,
    pub decoder: DecoderOutputV2,
    pub first_presented: Option<FirstPresentedV2>,
}

pub trait HostStreamControl: Send + Sync {
    fn supported(&self) -> bool;
    fn supports_live_bitrate(&self) -> bool {
        false
    }
    /// 返回编码器接受的目标 kbps。None 表示后端需要走原有的流切换。
    fn set_live_bitrate(
        &self,
        _lease: Arc<SessionLease>,
        _key: StreamKey,
        _budget: u32,
    ) -> MediaFuture<'_, Option<u32>> {
        Box::pin(async { Ok(None) })
    }
    fn displays(&self, _lease: &SessionLease) -> Option<StreamDisplayCatalog> {
        None
    }
    fn prepare(
        &self,
        lease: Arc<SessionLease>,
        request: StreamPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, StreamPermit>;
    fn drain_and_arm(
        &self,
        permit: StreamPermit,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostQuiescent>;
    fn observe(&self, permit: &StreamPermit) -> MediaResult<Option<HostStreamObservation>>;
    fn abort_prepare(&self, permit: StreamPermit) -> MediaFuture<'_, bool>;
    fn finish(&self, permit: StreamPermit) -> MediaFuture<'_, ()>;
}

pub trait ClientStreamControl: Send + Sync {
    fn supported(&self) -> bool;
    fn restart(
        &self,
        request: ClientStart,
        key: StreamKey,
        operation: OperationContext,
    ) -> MediaFuture<'_, MediaSessionId>;
}

pub trait RouteStreamControl: Send + Sync {
    fn supported(&self, route: &RouteLease) -> bool;
    fn quiesce(
        &self,
        route: Arc<RouteLease>,
        from: StreamRevision,
    ) -> MediaFuture<'_, RouteQuiescent>;
    fn activate(
        &self,
        route: Arc<RouteLease>,
        proof: RouteQuiescent,
        key: StreamKey,
    ) -> MediaFuture<'_, ()>;
}

pub trait ClientStreamObservation: Send + Sync {
    fn supported(&self) -> bool;
    fn arm(&self, key: StreamKey) -> MediaResult<ObservationTicket>;
    fn read(&self, ticket: &ObservationTicket) -> MediaResult<Option<DecoderObservation>>;
    fn retire(&self, ticket: ObservationTicket) -> MediaResult<()>;
}

/// 尚未装配时保持四项为空，不能据类型存在宣告支持流切换。
#[derive(Clone, Default)]
pub struct StreamAdaptersV2 {
    pub host: Option<Arc<dyn HostStreamControl>>,
    pub client: Option<Arc<dyn ClientStreamControl>>,
    pub route: Option<Arc<dyn RouteStreamControl>>,
    pub observation: Option<Arc<dyn ClientStreamObservation>>,
}
