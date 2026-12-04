// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::Engine;
use ornova::{DirectListener, Identity};
use serde_json::{json, Value};
use std::thread;
use std::time::Duration;

#[test]
fn authenticated_peer_silence_cannot_become_local_echo() {
    let mut listener = DirectListener::bind(
        Identity::generate().unwrap(),
        "127.0.0.1:0".parse().unwrap(),
        None,
    )
    .unwrap();
    let invite = listener.invite().unwrap();
    let peer = thread::spawn(move || {
        let mut session = listener.accept(Duration::from_secs(10)).unwrap();
        let received = session.recv(Duration::from_secs(5)).unwrap();
        assert_eq!(received[0], 1);
        assert_eq!(&received[17..], b"must cross the network");
        // 保持已认证会话但不发送诊断响应，验证客户端确实等待远端。
        thread::sleep(Duration::from_secs(4));
    });
    let engine = Engine::new(None).unwrap();
    engine
        .request("connect", &json!({"invite":invite}).to_string())
        .unwrap();
    let error = engine
        .request(
            "probe",
            &json!({"message":"must cross the network"}).to_string(),
        )
        .unwrap_err();
    assert_eq!(error.code, "timeout");
    let deadline = std::time::Instant::now() + Duration::from_secs(1);
    loop {
        let status: Value = serde_json::from_str(&engine.request("status", "{}").unwrap()).unwrap();
        if status["status"] == "failed" {
            break;
        }
        assert!(std::time::Instant::now() < deadline);
        thread::sleep(Duration::from_millis(10));
    }
    engine.shutdown();
    peer.join().unwrap();
}
