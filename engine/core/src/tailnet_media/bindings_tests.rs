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
        .project(&scope, &state, &mut value, now + Duration::from_secs(3600))
        .is_empty());
    assert_eq!(value["peers"][0]["ornova_device_id"], device);
    // 恢复在线后立即重新发起核实。
    state.peers[0].online = true;
    let mut online_value = serde_json::to_value(&state).unwrap();
    assert_eq!(
        cache.project(
            &scope,
            &state,
            &mut online_value,
            now + Duration::from_secs(3601)
        ),
        ["server"]
    );
}

#[test]
fn persisted_bindings_round_trip_and_reject_mismatched_scope() {
    let dir = std::env::temp_dir().join(format!("oreach-bindings-test-{}", random_id().unwrap()));
    let path = dir.join("oreach_tailnet_bindings.json");
    let scope = scope();
    let mut state = snapshot();
    let now = Instant::now();
    let device = "cd".repeat(32);

    let mut cache = Cache::default();
    let mut value = serde_json::to_value(&state).unwrap();
    assert_eq!(cache.project(&scope, &state, &mut value, now), ["server"]);
    cache
        .entries
        .get_mut("server")
        .unwrap()
        .confirmed(device.clone(), now);
    save_persisted(&path, &cache.snapshot_persisted(&scope));

    // 同 scope 加载后离线保留绑定，上线后仍立即重新核实。
    let mut restored = Cache {
        persisted: load_persisted(&path),
        ..Cache::default()
    };
    state.peers[0].online = false;
    let mut offline = serde_json::to_value(&state).unwrap();
    assert!(restored
        .project(&scope, &state, &mut offline, now)
        .is_empty());
    assert_eq!(offline["peers"][0]["ornova_device_id"], device);
    state.peers[0].online = true;
    let mut online = serde_json::to_value(&state).unwrap();
    assert_eq!(
        restored.project(&scope, &state, &mut online, now),
        ["server"]
    );

    // 不同 self_ts_id 或 profiles 拒绝复用磁盘绑定。
    let mut other_node = scope.clone();
    other_node.node = "other-self".into();
    let mut mismatched = Cache {
        persisted: load_persisted(&path),
        ..Cache::default()
    };
    let mut projected = serde_json::to_value(&state).unwrap();
    mismatched.project(&other_node, &state, &mut projected, now);
    assert!(projected["peers"][0]["ornova_device_id"].is_null());

    let mut other_profile = scope;
    other_profile.profiles = vec!["profile_2".into()];
    let mut mismatched_profile = Cache {
        persisted: load_persisted(&path),
        ..Cache::default()
    };
    let mut projected_profile = serde_json::to_value(&state).unwrap();
    mismatched_profile.project(&other_profile, &state, &mut projected_profile, now);
    assert!(projected_profile["peers"][0]["ornova_device_id"].is_null());

    let _ = std::fs::remove_dir_all(&dir);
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

#[test]
fn responder_without_control_profile_signs_device_proof_for_initiator_with_profile() {
    let responder_device = ornova::Identity::generate().unwrap();
    let initiator_device = ornova::Identity::generate().unwrap();
    let responder_state: Snapshot = serde_json::from_value(json!({
        "logged_in": true, "display_name": "user", "login_url": "", "backend_state": "Running",
        "self": {"id":"server", "name":"oreach-HEI1491-mofo"}, "local_addresses":["100.64.0.2"],
        "peers":[{"id":"client", "name":"phone", "addresses":["100.64.0.1"],
            "online":true,"same_account":true,"path":"unknown","measurement_state":"unmeasured"}]
    }))
    .unwrap();
    let responder_node_id = responder_node(&responder_state).unwrap();
    assert_eq!(responder_node_id, "server");

    // Responder has logged out of TS or lacks node/address -> rejected.
    let mut logged_out = responder_state.clone();
    logged_out.logged_in = false;
    assert!(responder_node(&logged_out).is_err());
    let mut missing_self = responder_state.clone();
    missing_self.self_node = None;
    assert!(responder_node(&missing_self).is_err());
    let mut empty_id = responder_state.clone();
    empty_id.self_node.as_mut().unwrap().id.clear();
    assert!(responder_node(&empty_id).is_err());
    let mut empty_addrs = responder_state;
    empty_addrs.local_addresses.clear();
    assert!(responder_node(&empty_addrs).is_err());

    // Responder has NO active control profile (has_scope = false), yet signs a valid proof
    // and returns Ok(None) so it does not cache the initiator locally.
    let initiator_challenge = random_id().unwrap();
    let mut captured_response = None;
    let cached_on_responder = respond_exchange(
        &responder_device,
        &responder_node_id,
        "client",
        &initiator_challenge,
        false,
        |response| {
            let reply =
                Proof::create(&initiator_device, "client", "server", &response.challenge).unwrap();
            captured_response = Some(response);
            Ok(reply)
        },
    )
    .unwrap();
    assert!(cached_on_responder.is_none());

    // Initiator WITH an Official control profile verifies the proof and projects ornova_device_id.
    let response = captured_response.unwrap();
    let verified_id = response
        .proof
        .verify("server", "client", &initiator_challenge)
        .unwrap();
    assert_eq!(verified_id, responder_device.device_id());

    let mut initiator_cache = Cache::default();
    let initiator_scope = scope();
    let initiator_state = snapshot();
    let now = Instant::now();
    let mut value = serde_json::to_value(&initiator_state).unwrap();
    assert_eq!(
        initiator_cache.project(&initiator_scope, &initiator_state, &mut value, now),
        ["server"]
    );
    initiator_cache
        .entries
        .get_mut("server")
        .unwrap()
        .confirmed(verified_id, now);
    let mut projected = serde_json::to_value(&initiator_state).unwrap();
    assert!(initiator_cache
        .project(&initiator_scope, &initiator_state, &mut projected, now)
        .is_empty());
    assert_eq!(
        projected["peers"][0]["ornova_device_id"],
        responder_device.device_id()
    );

    // Responder WITH an active control profile (has_scope = true) also verifies & returns peer ID.
    let cached_with_scope = respond_exchange(
        &responder_device,
        &responder_node_id,
        "client",
        &initiator_challenge,
        true,
        |response| Proof::create(&initiator_device, "client", "server", &response.challenge),
    )
    .unwrap();
    assert_eq!(
        cached_with_scope.as_deref(),
        Some(initiator_device.device_id().as_str())
    );
}
