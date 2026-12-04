// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use serde_json::{json, Value};

fn expected() -> MediaRouteBinding {
    MediaRouteBinding {
        profile_id: "profile".into(),
        route_id: "route".into(),
        session_id: "session".into(),
        peer_device_id: "peer".into(),
        peer_public_key: "key".into(),
        role: PlatformMediaRole::Client,
        generation: u64::MAX,
        grant: "media_session".into(),
    }
}
fn status() -> Value {
    json!({"profile_id":"profile", "route_id":"route", "session_id":"session",
        "control_session_id":"session", "peer_device_id":"peer", "peer_public_key":"key",
        "role":"client", "grant":"media_session", "status":"media_authorized",
        "protocol":"ornova/0.2", "transport":"quic-v1", "media_ready":false,
        "source":"self_hosted", "generation":u64::MAX})
}
#[test]
fn every_control_identity_field_must_match() {
    let expected = expected();
    assert!(expected.matches_status(&status()).is_ok());
    for key in [
        "profile_id",
        "route_id",
        "session_id",
        "control_session_id",
        "peer_device_id",
        "peer_public_key",
        "role",
        "grant",
        "status",
        "protocol",
        "transport",
        "source",
    ] {
        let mut wrong = status();
        wrong[key] = json!("other");
        assert!(expected.matches_status(&wrong).is_err(), "{key}");
        let mut missing = status();
        missing.as_object_mut().unwrap().remove(key);
        assert!(expected.matches_status(&missing).is_err(), "{key}");
    }
}
#[test]
fn generation_is_unsigned_exact_and_diagnostic_cannot_upgrade() {
    let mut expected = expected();
    let mut wrong = status();
    wrong["generation"] = json!(1);
    assert!(expected.matches_status(&wrong).is_err());
    wrong["generation"] = json!(u64::MAX.to_string());
    assert!(expected.matches_status(&wrong).is_err());
    expected.grant = "diagnostic_echo".into();
    assert!(expected.matches_status(&status()).is_err());
}
#[test]
fn host_role_is_explicit_and_not_streaming() {
    let mut expected = expected();
    expected.role = PlatformMediaRole::Host;
    assert!(expected.matches_status(&status()).is_err());
    let mut host = status();
    host["role"] = json!("host");
    assert!(expected.matches_status(&host).is_ok());
    host["media_ready"] = json!(true);
    assert!(expected.matches_status(&host).is_err());
}

#[cfg(windows)]
#[test]
fn pairing_store_is_scoped_to_profile_until_release() {
    use super::windows::ScopedSecrets;
    use crate::assembly::PlatformMediaSecrets;
    use std::sync::{Arc, Mutex};
    struct Memory(Arc<Mutex<Vec<String>>>);
    impl PlatformMediaSecrets for Memory {
        fn read(&self, key: String) -> Result<Option<Vec<u8>>, EngineError> {
            self.0.lock().unwrap().push(key);
            Ok(None)
        }
        fn write(&self, key: String, _: Vec<u8>) -> Result<(), EngineError> {
            self.0.lock().unwrap().push(key);
            Ok(())
        }
        fn remove(&self, key: String) -> Result<(), EngineError> {
            self.0.lock().unwrap().push(key);
            Ok(())
        }
    }
    let calls = Arc::new(Mutex::new(Vec::new()));
    let store = ScopedSecrets::new(Box::new(Memory(calls.clone())));
    let key = "gamestream/v1/peer/server_certificate_der".to_owned();
    store.bind(Some("profile-a"));
    store.read(key.clone()).unwrap();
    store.write(key.clone(), vec![1]).unwrap();
    store.bind(Some("profile-b"));
    store.read(key.clone()).unwrap();
    store.bind(None);
    store.remove(key.clone()).unwrap();
    let calls = calls.lock().unwrap();
    assert_eq!(calls[0], calls[1]);
    assert_ne!(calls[0], calls[2]);
    assert!(calls[0].starts_with("profile/"));
    assert!(calls[0].ends_with(&key));
    assert_eq!(calls[3], key);
}
