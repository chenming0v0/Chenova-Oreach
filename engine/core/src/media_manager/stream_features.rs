// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    state::{Auth, Running},
    stream_wire::Features,
};
use oreach_media_api::*;
use std::{collections::BTreeMap, sync::Arc};
#[derive(Default)]
pub(crate) struct FeatureState {
    pub context: Option<MediaContext>,
    pub local: Option<Features>,
    pub peer: Option<Features>,
}
impl Auth {
    pub fn receive_features(&self, features: Features) -> bool {
        if self.wire.profile != StreamControlProfile::StreamV2
            || self.lease.validate().is_err()
            || features.session_id != self.lease.descriptor().id
            || features.generation != self.lease.descriptor().generation
            || features.role == self.role
        {
            return false;
        }
        let mut state = self.features.lock().unwrap();
        let wire = state.context.as_ref().map(|c| c.wire_media_id).or_else(|| {
            self.remote_offer
                .lock()
                .unwrap()
                .as_ref()
                .map(|o| o.media_id)
        });
        if wire != Some(features.wire_media_id) {
            return false;
        }
        if let Some(old) = &state.peer {
            return old == &features;
        }
        state.peer = Some(features);
        true
    }
}
impl Running {
    pub fn local_features(&self, route: &RouteLease) -> Features {
        let a = &self.stream_adapters;
        let route_ready = self.stream_route_validation.is_some()
            && a.route.as_ref().is_some_and(|r| r.supported(route));
        let host = self.role == MediaRole::Host && a.host.as_ref().is_some_and(|h| h.supported());
        let client =
            self.role == MediaRole::Client && a.client.as_ref().is_some_and(|c| c.supported());
        let observer = a.observation.as_ref().is_some_and(|o| o.supported());
        Features {
            schema: "oreach.media.features".into(),
            version: StreamSchemaVersion,
            session_id: self.context.session_id.clone(),
            generation: self.context.generation,
            wire_media_id: self.context.wire_media_id,
            role: self.role,
            features: BTreeMap::from([
                (
                    "stream_change".into(),
                    if route_ready && (host || (client && observer)) {
                        2
                    } else {
                        0
                    },
                ),
                ("route_epoch".into(), if route_ready { 2 } else { 0 }),
                ("host_receipt".into(), if host { 2 } else { 0 }),
                ("paired_restart".into(), if client { 2 } else { 0 }),
            ]),
        }
    }
    pub fn stream_capability(&self) -> StreamCapabilityV2 {
        let version = self.auth.wire.profile.version();
        let f = self.auth.features.lock().unwrap();
        let local = f.local.as_ref();
        let peer = f.peer.as_ref();
        let adapters =
            local.is_some_and(|f| f.supports("stream_change") && f.supports("route_epoch"));
        let peer_ready = peer.is_some_and(|f| {
            f.supports("stream_change")
                && f.supports("route_epoch")
                && f.supports(if self.role == MediaRole::Client {
                    "host_receipt"
                } else {
                    "paired_restart"
                })
        });
        let reason = if version != 2 {
            Some(StreamErrorCodeV2::PeerStreamChangeUnsupported)
        } else if !adapters {
            Some(StreamErrorCodeV2::AdapterUnsupported)
        } else if !peer_ready {
            Some(StreamErrorCodeV2::PeerStreamChangeUnsupported)
        } else {
            None
        };
        StreamCapabilityV2 {
            control_version: version,
            route_epoch_version: if local.is_some_and(|f| f.supports("route_epoch")) {
                2
            } else {
                1
            },
            can_change_current: reason.is_none(),
            reason,
        }
    }
}
pub(crate) async fn announce(run: &Arc<Running>, route: &RouteLease) -> MediaResult<()> {
    if run.auth.wire.profile != StreamControlProfile::StreamV2 {
        return Ok(());
    }
    let features = run.local_features(route);
    run.auth.features.lock().unwrap().local = Some(features.clone());
    let wire = run.auth.wire.clone();
    tokio::task::spawn_blocking(move || wire.send_json(&features))
        .await
        .map_err(|_| {
            super::failure(
                MediaErrorCode::Internal,
                MediaStage::Request,
                "媒体能力发送任务异常",
            )
        })?
}
