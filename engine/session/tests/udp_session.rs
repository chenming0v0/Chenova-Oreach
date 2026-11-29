// SPDX-License-Identifier: AGPL-3.0-or-later
//! 真实 UDP 会话集成测试：握手、加密回显、篡改报文被忽略。

use std::sync::Arc;
use std::time::Duration;

use mofo_session::{ClientSession, HostSession, HANDSHAKE_TIMEOUT};
use mofo_tunnel::{PacketIo, TokioPacketIo};
use ornova::codec::Packet;
use ornova::crypto::IdentityKey;
use ornova::types::{MsgType, PacketHeader};

fn identity(seed: u8) -> Arc<IdentityKey> {
    Arc::new(IdentityKey::from_seed(&[seed; 32]))
}

#[tokio::test]
async fn handshake_echo_and_tamper_rejection() {
    let host_io: Arc<dyn PacketIo> = Arc::new(
        TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap(),
    );
    let host_addr = host_io.local_addr().unwrap();
    let host = HostSession::start(host_io, identity(2)).unwrap();

    let client_io: Arc<dyn PacketIo> = Arc::new(
        TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap(),
    );
    let mut client = ClientSession::connect(
        client_io.clone(),
        host_addr,
        identity(1),
        None,
        HANDSHAKE_TIMEOUT,
    )
    .await
    .unwrap();

    let expected = mofo_session::fingerprint_hex(&identity(2).fingerprint());
    assert_eq!(client.peer_fingerprint(), expected);

    client.send(b"ping").await.unwrap();
    let echo = client.recv(Duration::from_secs(3)).await.unwrap();
    assert_eq!(echo, b"ping");

    // 伪造损坏的 DATA 报文：host 应解密失败并忽略，随后正常报文仍可用。
    let bogus_header = PacketHeader::new(MsgType::Data, 20, 999).unwrap();
    let bogus = Packet {
        header: bogus_header,
        payload: vec![0u8; 20],
    };
    client_io
        .send_to(&bogus.to_bytes(), host_addr)
        .await
        .unwrap();

    client.send(b"still-alive").await.unwrap();
    let echo = client.recv(Duration::from_secs(3)).await.unwrap();
    assert_eq!(echo, b"still-alive");

    client.close().await.unwrap();
    host.stop();
}

#[tokio::test]
async fn rejects_wrong_expected_fingerprint() {
    let host_io: Arc<dyn PacketIo> = Arc::new(
        TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap(),
    );
    let host_addr = host_io.local_addr().unwrap();
    let host = HostSession::start(host_io, identity(4)).unwrap();

    let client_io: Arc<dyn PacketIo> = Arc::new(
        TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap(),
    );
    let result = ClientSession::connect(
        client_io,
        host_addr,
        identity(3),
        Some("00000000000000000000000000000000"),
        HANDSHAKE_TIMEOUT,
    )
    .await;
    assert!(matches!(
        result,
        Err(mofo_session::SessionError::FingerprintMismatch { .. })
    ));
    host.stop();
}
