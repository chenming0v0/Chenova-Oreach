// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use serde_json::json;

fn snapshot() -> Snapshot {
    serde_json::from_value(json!({
        "logged_in": true, "display_name": "user", "login_url": "", "backend_state": "Running",
        "self": {"id":"client", "name":"same-mofo"}, "local_addresses":["100.64.0.1"],
        "peers":[{"id":"server", "name":"same-mofo", "addresses":["100.64.0.2"],
            "online":true,"same_account":true,"path":"unknown","measurement_state":"unmeasured"}]
    }))
    .unwrap()
}

fn scope() -> Scope {
    Scope {
        generation: 1,
        node: "client".into(),
        addresses: vec!["100.64.0.1".into()],
        profiles: vec!["profile_1".into()],
    }
}

#[test]
fn proof_binds_both_native_nodes_and_unique_challenge_to_the_signing_device() {
    let device = ornova::Identity::generate().unwrap();
    let first = random_id().unwrap();
    let second = random_id().unwrap();
    let mut proof = Proof::create(&device, "server", "client", &first).unwrap();
    assert_eq!(
        proof.verify("server", "client", &first).unwrap(),
        device.device_id()
    );
    assert!(proof.verify("server", "client", &second).is_err());
    assert!(proof.verify("client", "server", &first).is_err());
    assert!(proof.verify("other", "client", &first).is_err());
    assert!(proof.verify("server", "other", &first).is_err());
    assert!(Proof::create(&device, "client", "client", &first).is_err());
    assert!(Proof::create(&device, "server", "client", "short").is_err());
    proof.public_key = URL_SAFE_NO_PAD.encode(ornova::Identity::generate().unwrap().public_key());
    assert!(proof.verify("server", "client", &first).is_err());
    assert!(
        serde_json::from_value::<Proof>(json!({"ornova_device_id":device.device_id()})).is_err()
    );
}

#[test]
fn read_only_queries_cannot_be_media_requests_or_accept_a_claimed_identity() {
    let challenge = random_id().unwrap();
    let request = json!({"kind":"identify_device_v1", "challenge":challenge});
    assert!(matches!(
        serde_json::from_value::<Message>(request.clone()),
        Ok(Message::IdentifyDeviceV1 { .. })
    ));
    for key in ["requested_grant", "peer_id", "ornova_device_id"] {
        let mut bad = request.clone();
        bad[key] = json!("media_session");
        assert!(serde_json::from_value::<Message>(bad).is_err());
    }
}

#[test]
fn cached_mapping_survives_rename_and_a_short_offline_interval_but_does_not_grant_a_route() {
    let mut cache = Cache::default();
    let scope = scope();
    let mut state = snapshot();
    let now = Instant::now();
    let mut value = serde_json::to_value(&state).unwrap();
    assert_eq!(cache.project(&scope, &state, &mut value, now), ["server"]);
    assert!(value["peers"][0]["ornova_device_id"].is_null());
    assert!(cache.project(&scope, &state, &mut value, now).is_empty());
    let device = "ad".repeat(32);
    cache
        .entries
        .get_mut("server")
        .unwrap()
        .confirmed(device.clone(), now);
    state.peers[0].name = "renamed-mofo".into();
    state.peers[0].online = false;
    assert!(cache.project(&scope, &state, &mut value, now).is_empty());
    assert_eq!(value["peers"][0]["ornova_device_id"], device);
    assert!(remote_peer(&state, "server").is_err());
    let mut value = serde_json::to_value(&state).unwrap();
    assert!(cache
        .project(&scope, &state, &mut value, now + OFFLINE_GRACE)
        .is_empty());
    assert!(value["peers"][0]["ornova_device_id"].is_null());
}

#[test]
fn registration_uses_the_same_backoff_as_periodic_snapshots() {
    let mut cache = Cache::default();
    let scope = scope();
    let state = snapshot();
    let now = Instant::now();
    let mut warmup = Value::Null;
    assert_eq!(cache.project(&scope, &state, &mut warmup, now), ["server"]);
    let mut value = serde_json::to_value(&state).unwrap();
    assert!(cache.project(&scope, &state, &mut value, now).is_empty());
    assert_eq!(
        cache.project(&scope, &state, &mut value, now + Duration::from_secs(5)),
        ["server"]
    );
    assert!(cache
        .project(&scope, &state, &mut value, now + Duration::from_secs(10))
        .is_empty());
    cache
        .entries
        .get_mut("server")
        .unwrap()
        .confirmed("ad".repeat(32), now);
    assert!(cache.project(&scope, &state, &mut warmup, now).is_empty());
    assert!(warmup.is_null());
}

#[test]
fn retry_backoff_progresses_smoothly_and_reset_clears_only_unresolved_delay() {
    let mut cache = Cache::default();
    let scope = scope();
    let state = snapshot();
    let now = Instant::now();
    let mut value = serde_json::to_value(&state).unwrap();

    // Attempt 1 -> 5s
    assert_eq!(cache.project(&scope, &state, &mut value, now), ["server"]);
    assert!(cache
        .project(&scope, &state, &mut value, now + Duration::from_secs(4))
        .is_empty());
    // Attempt 2 -> 15s
    assert_eq!(
        cache.project(&scope, &state, &mut value, now + Duration::from_secs(5)),
        ["server"]
    );
    assert!(cache
        .project(&scope, &state, &mut value, now + Duration::from_secs(19))
        .is_empty());
    // Attempt 3 -> 30s
    assert_eq!(
        cache.project(&scope, &state, &mut value, now + Duration::from_secs(20)),
        ["server"]
    );
    assert!(cache
        .project(&scope, &state, &mut value, now + Duration::from_secs(49))
        .is_empty());
    // Attempt 4 -> 60s
    assert_eq!(
        cache.project(&scope, &state, &mut value, now + Duration::from_secs(50)),
        ["server"]
    );
    assert!(cache
        .project(&scope, &state, &mut value, now + Duration::from_secs(109))
        .is_empty());

    // Explicit reset makes unresolved peer eligible immediately.
    let reset_at = now + Duration::from_secs(55);
    cache.reset_backoff(reset_at);
    assert_eq!(
        cache.project(&scope, &state, &mut value, reset_at),
        ["server"]
    );

    // Verified entries keep their device id and do not get wiped by reset_backoff.
    let device = "ab".repeat(32);
    cache
        .entries
        .get_mut("server")
        .unwrap()
        .confirmed(device.clone(), reset_at);
    let later = reset_at + Duration::from_secs(1);
    cache.reset_backoff(later);
    let mut projected = serde_json::to_value(&state).unwrap();
    assert!(cache
        .project(&scope, &state, &mut projected, later)
        .is_empty());
    assert_eq!(projected["peers"][0]["ornova_device_id"], device);
}

#[test]
fn stale_or_ambiguous_identity_discards_display_evidence() {
    let now = Instant::now();
    for case in 0..8 {
        let mut scope = scope();
        let mut state = snapshot();
        let mut cache = Cache::default();
        let mut value = serde_json::to_value(&state).unwrap();
        cache.project(&scope, &state, &mut value, now);
        cache
            .entries
            .get_mut("server")
            .unwrap()
            .confirmed("ad".repeat(32), now);
        match case {
            0 => scope.profiles[0] = "profile_2".into(),
            1 => scope.node = "other".into(),
            2 => scope.generation += 1,
            3 => state.peers[0].addresses[0] = "100.64.0.3".into(),
            4 => state.peers[0].same_account = false,
            5 => state.peers.push(state.peers[0].clone()),
            6 => state.peers[0].id = "other".into(),
            _ => scope.addresses[0] = "100.64.0.4".into(),
        }
        let mut projected = serde_json::to_value(&state).unwrap();
        let work = cache.project(&scope, &state, &mut projected, now);
        assert!(
            projected["peers"][0]["ornova_device_id"].is_null(),
            "case {case}"
        );
        if matches!(case, 4 | 5) {
            assert!(work.is_empty());
        }
    }
}
