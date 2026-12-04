// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::coordination::{self, ApprovedContext, ContextRegistry};
use ornova::{
    invite::{unix_time, Candidate},
    CancelHandle, Identity,
};
use std::{net::UdpSocket, thread, time::Duration};

#[test]
fn approved_material_to_mtls_echo_and_context_not_reissued() {
    let host = Identity::generate().unwrap();
    let client = Identity::generate().unwrap();
    let a = UdpSocket::bind("127.0.0.1:0").unwrap();
    let b = UdpSocket::bind("127.0.0.1:0").unwrap();
    let aa = a.local_addr().unwrap();
    let ba = b.local_addr().unwrap();
    let approved = ApprovedContext {
        grant: ornova::Grant::DiagnosticEcho,
        context_id: [1; 16],
        admission_secret: [2; 32],
        expires_at: unix_time().unwrap() + 60,
        session_id: [3; 16],
        responder_public_key: host.public_key(),
        responder_transport_identity: host.transport_identity().unwrap(),
        responder_candidates: vec![Candidate {
            kind: "host".into(),
            family: 4,
            ip: ba.ip(),
            port: ba.port(),
        }],
    };
    let registry = ContextRegistry::default();
    let client_transport = client.transport_identity().unwrap();
    let mut listener = registry
        .listener(
            host.clone(),
            b,
            &approved,
            client.public_key(),
            &client_transport,
            vec![aa],
        )
        .unwrap();
    let repeat = registry.listener(
        host.clone(),
        UdpSocket::bind("127.0.0.1:0").unwrap(),
        &approved,
        client.public_key(),
        &client_transport,
        vec![aa],
    );
    assert_eq!(repeat.err().unwrap().code, "invitation_used");
    let server = thread::spawn(move || {
        let mut session = listener.accept(Duration::from_secs(5)).unwrap();
        let data = session.recv(Duration::from_secs(5)).unwrap();
        session.send(&data).unwrap();
        let _ = session.recv(Duration::from_secs(5));
    });
    let mut session = coordination::connect(
        client,
        a,
        &approved,
        host.public_key(),
        Duration::from_secs(5),
        CancelHandle::new(),
    )
    .unwrap();
    session.send(b"approved context").unwrap();
    assert_eq!(
        session.recv(Duration::from_secs(5)).unwrap(),
        b"approved context"
    );
    session.close().unwrap();
    server.join().unwrap();
}
