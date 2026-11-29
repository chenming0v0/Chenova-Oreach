// SPDX-License-Identifier: AGPL-3.0-or-later

//! 对真实 Onexus server 的信令链路测试（需显式启用）：
//! `ONEXUS_SMOKE_URL=https://127.0.0.1:47991 ONEXUS_SMOKE_FP=... cargo test -p mofo-session --test signaling_live -- --ignored`

use base64::engine::general_purpose::STANDARD;
use base64::Engine as _;
use mofo_session::signal::SignalingClient;
use ornova::crypto::identity::fingerprint_hex;
use ornova::crypto::IdentityKey;
use ornova::types::{Candidate, CandidateType};

#[tokio::test]
#[ignore = "需要真实 Onexus server"]
async fn signaling_against_live_server() {
    let url = std::env::var("ONEXUS_SMOKE_URL").expect("需要 ONEXUS_SMOKE_URL");
    let fingerprint = std::env::var("ONEXUS_SMOKE_FP").ok();

    let identity_a = IdentityKey::generate();
    let identity_b = IdentityKey::generate();
    let id_a = fingerprint_hex(&identity_a.public());
    let id_b = fingerprint_hex(&identity_b.public());
    let pub_a = STANDARD.encode(identity_a.public());
    let pub_b = STANDARD.encode(identity_b.public());

    let client_a = SignalingClient::new_with_pin(&url, fingerprint.clone()).expect("客户端 A");
    let client_b = SignalingClient::new_with_pin(&url, fingerprint).expect("客户端 B");

    let registration = client_a
        .register_and_publish(&id_a, &pub_a, Some("live-a"), 42001)
        .await
        .expect("A 注册");
    assert!(!registration.ticket.is_empty());
    client_b
        .register_and_publish(&id_b, &pub_b, Some("live-b"), 42002)
        .await
        .expect("B 注册");

    let address = client_a.lookup(&id_b).await.expect("A 查询 B");
    assert!(address.target.online, "B 应在线");
    assert_eq!(address.target.device_id, id_b);
    assert!(
        !address.target.candidates.is_empty(),
        "B 的候选应可见: {:?}",
        address.target.candidates
    );

    let session = client_a
        .create_session(
            &id_b,
            vec![Candidate {
                candidate_type: CandidateType::Srflx,
                ip: "127.0.0.1".to_string(),
                port: 42001,
            }],
        )
        .await
        .expect("创建会话");
    assert!(!session.session_id.is_empty());
    println!(
        "LIVE SIGNALING OK: A={id_a} B={id_b} session={}",
        session.session_id
    );
}
