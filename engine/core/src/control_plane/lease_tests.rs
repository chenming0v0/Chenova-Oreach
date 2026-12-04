// SPDX-License-Identifier: AGPL-3.0-only
//! 纯快照/单调时钟边界，不冒充真实HTTP、TLS或媒体运行；仅在云端执行。
use super::{
    lease_state::{MediaLease, ServerClock, SessionAuthorization},
    SessionGrant,
};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use serde_json::{json, Value};
use std::{
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
fn fixture() -> Value {
    let peer = |key: [u8; 32]| {
        json!({"device_id":ornova::identity::hex(&ornova::identity::device_id(&key)),
        "identity_key":{"algorithm":"Ed25519","public_key":URL_SAFE_NO_PAD.encode(key)}})
    };
    json!({"session_id":"11".repeat(16),"initiator":peer([1;32]),"target":peer([2;32]),
        "requested_grant":"media_session","wire_version":"ornova/0.2","state":"accepted","revision":4,
        "created_at":960,"coordination_expires_at":1090,"expires_at":1090,
        "media_lease":{"max_expires_at":29770,"renew_after_seconds":30,"initiator_expires_at":1090,
            "target_expires_at":1090,"initiator_generation":0,"target_generation":0}})
}
fn auth(v: &Value, initiator: bool) -> SessionAuthorization {
    SessionAuthorization::new(
        v,
        initiator,
        SessionGrant::MediaSession,
        ServerClock::new(Instant::now(), 1000),
    )
    .unwrap()
}
fn renewed(v: &Value, initiator: bool, generation: u64, expiry: u64) -> Value {
    let mut next = v.clone();
    let role = if initiator { "initiator" } else { "target" };
    next["media_lease"][format!("{role}_generation")] = json!(generation);
    next["media_lease"][format!("{role}_expires_at")] = json!(expiry);
    next["expires_at"] = json!(next["media_lease"]["initiator_expires_at"]
        .as_u64()
        .unwrap()
        .min(next["media_lease"]["target_expires_at"].as_u64().unwrap()));
    next["revision"] = json!(v["revision"].as_u64().unwrap() + 1);
    next
}
#[test]
fn both_roles_retry_same_generation_and_shared_deadline_really_moves() {
    for initiator in [true, false] {
        let initial = fixture();
        let shared = Arc::new(Mutex::new(auth(&initial, initiator)));
        let retained = shared.clone();
        assert_eq!(shared.lock().unwrap().begin_renewal().unwrap(), Some(1));
        assert_eq!(shared.lock().unwrap().begin_renewal().unwrap(), Some(1));
        let own = renewed(&initial, initiator, 1, 1120);
        shared.lock().unwrap().apply(&own).unwrap();
        assert_eq!(retained.lock().unwrap().expires_at, 1090);
        let both = renewed(&own, !initiator, 1, 1115);
        shared.lock().unwrap().apply(&both).unwrap();
        assert_eq!(retained.lock().unwrap().expires_at, 1115);
        assert_eq!(shared.lock().unwrap().begin_renewal().unwrap(), Some(2));
        shared.lock().unwrap().apply(&both).unwrap();
        assert_eq!(shared.lock().unwrap().begin_renewal().unwrap(), Some(2));
        assert!(!shared.lock().unwrap().apply(&initial).unwrap());
        retained
            .lock()
            .unwrap()
            .validate(Instant::now() + Duration::from_secs(95))
            .unwrap();
    }
}
#[test]
fn terminal_wins_over_stale_revision_and_expiry_or_stop_cannot_resurrect() {
    for mode in ["terminal", "expired", "stop"] {
        let v = fixture();
        let mut s = auth(&v, true);
        s.begin_renewal().unwrap();
        match mode {
            "terminal" => {
                let mut terminal = v.clone();
                terminal["state"] = json!("closed");
                terminal["revision"] = json!(1);
                terminal.as_object_mut().unwrap().remove("media_lease");
                assert!(!s.apply(&terminal).unwrap());
            }
            "expired" => {
                assert!(s
                    .validate(Instant::now() + Duration::from_secs(120))
                    .is_err());
            }
            _ => s.revoke(),
        }
        assert!(s.apply(&renewed(&v, true, 1, 1120)).is_err());
        assert!(s.begin_renewal().is_err());
    }
}
#[test]
fn binding_maximum_coordination_generation_and_common_expiry_are_checked() {
    let v = fixture();
    let cases = [
        ("session_id", json!("22".repeat(16))),
        ("requested_grant", json!("diagnostic_echo")),
        ("initiator", v["target"].clone()),
        ("target", v["initiator"].clone()),
        ("coordination_expires_at", json!(1100)),
        ("created_at", json!(961)),
        ("expires_at", json!(1120)),
        ("state", json!("pending")),
    ];
    for (field, value) in cases {
        let mut s = auth(&v, true);
        s.begin_renewal().unwrap();
        let mut bad = renewed(&v, true, 1, 1120);
        bad[field] = value;
        assert!(s.apply(&bad).is_err(), "{field}");
        assert!(s.validate(Instant::now()).is_err());
    }
    for field in [
        "max_expires_at",
        "initiator_generation",
        "target_expires_at",
        "renew_after_seconds",
    ] {
        let mut s = auth(&v, true);
        s.begin_renewal().unwrap();
        let mut bad = renewed(&v, true, 1, 1120);
        bad["media_lease"][field] = json!(99999);
        assert!(s.apply(&bad).is_err(), "{field}");
    }
    let mut s = auth(&v, true);
    s.begin_renewal().unwrap();
    let good = renewed(&v, true, 1, 1120);
    s.apply(&good).unwrap();
    let mut same_revision = renewed(&good, false, 1, 1115);
    same_revision["revision"] = good["revision"].clone();
    assert!(s.apply(&same_revision).is_err());
}
#[test]
fn old_accepted_and_diagnostic_never_acquire_renewal_and_maximum_is_fixed() {
    let v = fixture();
    for grant in [SessionGrant::MediaSession, SessionGrant::DiagnosticEcho] {
        let mut old = v.clone();
        old.as_object_mut().unwrap().remove("media_lease");
        old["requested_grant"] = json!(grant);
        let mut s =
            SessionAuthorization::new(&old, true, grant, ServerClock::new(Instant::now(), 1000))
                .unwrap();
        assert_eq!(s.begin_renewal().unwrap(), None);
        let mut upgrade = v.clone();
        upgrade["revision"] = json!(5);
        assert!(s.apply(&upgrade).is_err());
    }
    let mut capped = v;
    for field in ["initiator_expires_at", "target_expires_at"] {
        capped["media_lease"][field] = json!(29770);
    }
    capped["expires_at"] = json!(29770);
    assert!(MediaLease::parse(&capped, 29700).is_ok());
    let clock = ServerClock::new(Instant::now(), 29700);
    let mut state =
        SessionAuthorization::new(&capped, true, SessionGrant::MediaSession, clock).unwrap();
    assert!(state.validate(clock.deadline(29770).unwrap()).is_err());
    capped["media_lease"]["max_expires_at"] = json!(29771);
    assert!(MediaLease::parse(&capped, 29700).is_err());
}
#[test]
fn monotonic_deadline_accounts_for_round_trip_and_does_not_use_local_wall_clock() {
    let sent = Instant::now() - Duration::from_secs(5);
    let clock = ServerClock::new(sent, 1000);
    assert_eq!(
        clock.deadline(1120).unwrap(),
        sent + Duration::from_secs(119)
    );
    let mut state =
        SessionAuthorization::new(&fixture(), true, SessionGrant::MediaSession, clock).unwrap();
    assert!(state.validate(clock.deadline(1090).unwrap()).is_err());
    assert!(state.apply(&fixture()).is_err());
}

#[test]
fn concurrent_terminal_and_renewal_leave_retained_authorization_revoked() {
    let v = fixture();
    let shared = Arc::new(Mutex::new(auth(&v, true)));
    shared.lock().unwrap().begin_renewal().unwrap();
    let renewed = renewed(&v, true, 1, 1120);
    let mut terminal = v;
    terminal["state"] = json!("closed");
    terminal["revision"] = json!(1);
    let barrier = Arc::new(std::sync::Barrier::new(3));
    let mut workers = Vec::new();
    for value in [renewed, terminal] {
        let shared = shared.clone();
        let barrier = barrier.clone();
        workers.push(std::thread::spawn(move || {
            barrier.wait();
            let _ = shared.lock().unwrap().apply(&value);
        }));
    }
    barrier.wait();
    for worker in workers {
        worker.join().unwrap();
    }
    assert!(shared.lock().unwrap().validate(Instant::now()).is_err());
    assert!(shared.lock().unwrap().begin_renewal().is_err());
}
