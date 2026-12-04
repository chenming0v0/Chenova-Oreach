// SPDX-License-Identifier: AGPL-3.0-only
use oreach_engine::{
    assembly::{MediaRouteBinding, PlatformMediaRole},
    Engine,
};

#[test]
fn shell_binding_cannot_manufacture_a_trusted_route() {
    let engine = Engine::new(None).unwrap();
    let binding = MediaRouteBinding {
        profile_id: "profile".into(),
        route_id: "route".into(),
        session_id: "session".into(),
        peer_device_id: "peer".into(),
        peer_public_key: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA".into(),
        role: PlatformMediaRole::Client,
        generation: 1,
        grant: "media_session".into(),
    };
    assert!(engine.clone().media_route_takeover(binding).is_err());
    assert!(engine
        .request("media.route.takeover".into(), "{}".into())
        .is_err());
    assert!(engine.media_offer().is_err());
    engine.shutdown_media().unwrap();
}
