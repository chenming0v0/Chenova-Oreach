// SPDX-License-Identifier: AGPL-3.0-only
use oreach_engine::{
    android_assembly::AndroidMediaRouteBinding,
    assembly::{MediaRouteBinding, PlatformMediaRole},
    Engine,
};
#[test]
fn both_platforms_reject_unapproved_tailnet_descriptions() {
    let engine = Engine::new(None).unwrap();
    assert!(engine
        .clone()
        .media_route_takeover(MediaRouteBinding {
            profile_id: String::new(),
            peer_public_key: String::new(),
            route_id: "tailnet-route".into(),
            session_id: "session".into(),
            peer_device_id: "stable-peer".into(),
            role: PlatformMediaRole::Client,
            generation: 1,
            grant: "media_session".into(),
        })
        .is_err());
    assert!(engine
        .clone()
        .android_media_take_route(AndroidMediaRouteBinding {
            profile_id: String::new(),
            peer_public_key: String::new(),
            route_id: "tailnet-route".into(),
            session_id: "session".into(),
            peer_device_id: "stable-peer".into(),
            role: PlatformMediaRole::Host,
            generation: 1,
            grant: "media_session".into(),
        })
        .is_err());
    assert!(!engine.android_media_is_authorized(1, 0, 0, engine.platform_token()));
    assert!(engine.take_tailnet_media("tailnet-route").is_err());
    assert!(engine.media_offer().is_err());
    engine.shutdown_media().unwrap();
}
