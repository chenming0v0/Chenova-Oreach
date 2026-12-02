// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::media::{MediaManager, StreamRouteEvent};
use oreach_media_api::*;
use oreach_media_transport::{GameStreamProxy, RouteEpochEvents, RouteStreamConfig};
use std::sync::Arc;

struct EpochEvents(Arc<StreamRouteEvent>);
impl RouteEpochEvents for EpochEvents {
    fn connection_closed(&self, key: &StreamKey, channel: MediaChannel, error: MediaError) {
        (self.0)(key, channel, error);
    }
}

pub(crate) fn route_config(
    manager: &MediaManager,
    profile: StreamControlProfile,
) -> RouteStreamConfig {
    RouteStreamConfig::negotiated(
        profile,
        Arc::new(EpochEvents(manager.stream_route_events())),
    )
}

/// 原route和扩展必须使用同一proxy；每次批准重新登记当前路径校验。
pub(crate) fn install(
    manager: &MediaManager,
    proxy: Arc<GameStreamProxy>,
    mut adapters: StreamAdaptersV2,
) -> MediaResult<()> {
    adapters.route = Some(proxy.clone());
    manager.configure_stream_v2(adapters)?;
    manager.configure_stream_route_validation(Arc::new(move |route| {
        proxy.check_stream_mtu(route).map(|_| ())
    }))
}
