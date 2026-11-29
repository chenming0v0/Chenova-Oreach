// SPDX-License-Identifier: AGPL-3.0-only
use super::{material, now};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ornova::Identity;
use serde_json::{json, Value};
fn peer(i: &Identity) -> Value {
    json!({"device_id":i.device_id(),"identity_key":{"algorithm":"Ed25519","public_key":URL_SAFE_NO_PAD.encode(i.public_key())}})
}
fn approved(a: &Identity, b: &Identity) -> Value {
    let time = now().unwrap();
    let set = |i: &Identity| json!({"device_id":i.device_id(),"candidate_generation":1,"transport_identity":i.transport_identity().unwrap(),"candidates":[{"kind":"host","transport":"udp","address":"127.0.0.1","port":40000,"expires_at":time+40}]});
    json!({"session_id":"11".repeat(16),"initiator":peer(a),"target":peer(b),"wire_version":"ornova/0.2","requested_grant":"diagnostic_echo","state":"accepted","expires_at":time+120,
        "admission":{"context_id":"22".repeat(16),"admission_secret":URL_SAFE_NO_PAD.encode([7;32]),"expires_at":time+60},"candidate_sets":[set(a),set(b)]})
}
#[test]
fn accepted_material_requires_participants_valid_grant_and_live_candidate_certificates() {
    let a = Identity::generate().unwrap();
    let b = Identity::generate().unwrap();
    let v = approved(&a, &b);
    material::validate(&v, &a, false, &b.public_key()).unwrap();
    assert!(material::materials(&v).unwrap().is_some());
    let mut wrong = v.clone();
    wrong["requested_grant"] = json!("remote_control");
    assert_eq!(
        material::validate(&wrong, &a, false, &b.public_key())
            .unwrap_err()
            .code,
        "permission_denied"
    );
    let mut wrong = v.clone();
    wrong["target"]["device_id"] = json!(a.device_id());
    assert!(material::validate(&wrong, &a, false, &b.public_key()).is_err());
    let mut expired = v.clone();
    expired["admission"]["expires_at"] = json!(now().unwrap());
    assert!(material::materials(&expired).is_err());
    let mut expired = v.clone();
    expired["candidate_sets"][0]["candidates"][0]["expires_at"] = json!(now().unwrap());
    assert!(material::materials(&expired).unwrap().is_none());
    let mut wrong = v.clone();
    wrong["candidate_sets"][0]["transport_identity"] =
        v["candidate_sets"][1]["transport_identity"].clone();
    assert!(material::materials(&wrong).is_err());
    let mut duplicate = v.clone();
    duplicate["candidate_sets"][1] = v["candidate_sets"][0].clone();
    assert!(material::materials(&duplicate).is_err());
}
