// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    state::{Auth, Running},
    stream_wire::{DisplayCatalogFrame, Features},
};
use oreach_media_api::*;
use std::{collections::BTreeMap, sync::Arc};
#[derive(Default)]
pub(crate) struct FeatureState {
    pub context: Option<MediaContext>,
    pub local: Option<Features>,
    pub peer: Option<Features>,
    pub pending_displays: Option<DisplayCatalogFrame>,
    pub peer_displays: Option<StreamDisplayCatalog>,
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

    pub fn send_ready_displays(&self) -> MediaResult<()> {
        let frame = {
            let mut state = self.features.lock().unwrap();
            if state
                .peer
                .as_ref()
                .is_some_and(|peer| peer.supports("display_switch"))
            {
                state.pending_displays.take()
            } else {
                None
            }
        };
        if let Some(frame) = frame {
            self.wire.send_json(&frame)?;
        }
        Ok(())
    }

    pub fn receive_displays(&self, frame: DisplayCatalogFrame) {
        if self.role != MediaRole::Client || self.lease.validate().is_err() {
            return;
        }
        let mut state = self.features.lock().unwrap();
        let Some(peer) = state
            .peer
            .as_ref()
            .filter(|peer| peer.supports("display_switch"))
        else {
            return;
        };
        if frame.session_id == peer.session_id
            && frame.generation == peer.generation
            && frame.wire_media_id == peer.wire_media_id
            && state.peer_displays.is_none()
        {
            state.peer_displays = Some(frame.catalog);
        }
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
    pub fn supports_live_bitrate(&self) -> bool {
        let state = self.auth.features.lock().unwrap();
        [&state.local, &state.peer]
            .iter()
            .all(|f| f.as_ref().is_some_and(|f| f.supports("live_bitrate")))
    }
    pub fn peer_supports_display_switch(&self) -> bool {
        let state = self.auth.features.lock().unwrap();
        state
            .local
            .as_ref()
            .is_some_and(|local| local.supports("display_switch"))
            && state
                .peer
                .as_ref()
                .is_some_and(|peer| peer.supports("display_switch"))
    }

    pub fn peer_displays(&self) -> Option<StreamDisplayCatalog> {
        let mut catalog = self.auth.features.lock().unwrap().peer_displays.clone()?;
        let state = self.state.lock().unwrap();
        if let Some(record) = state.stream.records.iter().rev().find(|record| {
            record.status.outcome == StreamOutcomeV2::Applied && record.changed_display.is_some()
        }) {
            let display = record.changed_display.as_ref()?;
            catalog.active_display = display.clone();
            catalog.super_screen_active = record.display_id.as_deref() == Some(SUPER_SCREEN_ID);
        }
        Some(catalog)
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
    let mut features = run.local_features(route);
    let auth = run.auth.clone();
    let host = run
        .stream_adapters
        .host
        .clone()
        .filter(|_| run.role == MediaRole::Host);
    tokio::task::spawn_blocking(move || {
        if auth.role == MediaRole::Client
            || host.as_ref().is_some_and(|h| h.supports_live_bitrate())
        {
            features.features.insert("live_bitrate".into(), 2);
        }
        let catalog = host
            .filter(|_| features.supports("stream_change"))
            .and_then(|host| host.displays(&auth.lease));
        if catalog.is_some() || auth.role == MediaRole::Client {
            features.features.insert("display_switch".into(), 2);
        }
        auth.wire.send_json(&features)?;
        let frame = catalog.map(|catalog| DisplayCatalogFrame {
            schema: "oreach.media.displays".into(),
            version: StreamSchemaVersion,
            session_id: features.session_id.clone(),
            generation: features.generation,
            wire_media_id: features.wire_media_id,
            catalog,
        });
        {
            let mut state = auth.features.lock().unwrap();
            state.local = Some(features);
            state.pending_displays = frame;
        }
        auth.send_ready_displays()
    })
    .await
    .map_err(|_| {
        super::failure(
            MediaErrorCode::Internal,
            MediaStage::Request,
            "媒体能力发送任务异常",
        )
    })?
}
