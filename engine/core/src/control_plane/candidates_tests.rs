use super::*;
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use std::{
    net::UdpSocket,
    sync::atomic::AtomicBool,
    thread,
    time::{Duration, Instant},
};

use super::*;
use std::{net::UdpSocket, thread};

const SESSION_ID: &str = "11111111111111111111111111111111";
const DEVICE_ID: &str = "2222222222222222222222222222222222222222222222222222222222222222";
const TEST_TICKET: &str = "synthetic-punch-ticket-v1-opaque-test-value";

fn accepted_session() -> Value {
    json!({
        "session_id":SESSION_ID,
        "expires_at":1200,
        "coordination_expires_at":1200,
        "admission":{"expires_at":1100}
    })
}

fn response() -> Value {
    json!({
        "session_id":SESSION_ID,
        "device_id":DEVICE_ID,
        "ticket":TEST_TICKET,
        "expires_at":1020,
        "udp_endpoints":[{"host":"stun.example.invalid","port":3478,"transport":"udp"}],
        "relay_allowed":false
    })
}

fn test_grant(endpoints: Vec<PunchEndpoint>) -> PunchGrant {
    PunchGrant {
        ticket: Zeroizing::new(TEST_TICKET.to_owned()),
        expires_at: 1020,
        endpoints,
    }
}

fn endpoint(address: SocketAddr) -> PunchEndpoint {
    PunchEndpoint {
        host: address.ip().to_string(),
        port: address.port(),
    }
}

fn request_username(packet: &[u8]) -> Option<&[u8]> {
    if packet.len() < 20 || packet[..2] != [0, 1] {
        return None;
    }
    let mut offset = 20;
    while offset + 4 <= packet.len() {
        let kind = u16::from_be_bytes([packet[offset], packet[offset + 1]]);
        let len = usize::from(u16::from_be_bytes([packet[offset + 2], packet[offset + 3]]));
        let start = offset + 4;
        let end = start.checked_add(len)?;
        if end > packet.len() {
            return None;
        }
        if kind == 0x0006 {
            return Some(&packet[start..end]);
        }
        offset = (end + 3) & !3;
    }
    None
}

#[test]
fn punch_is_requested_only_for_enabled_non_relay_media_sessions() {
    let enabled = json!({"features":{"punch":true}});
    let disabled = json!({"features":{"punch":false}});
    assert!(punch_enabled(SessionGrant::MediaSession, false, &enabled));
    assert!(!punch_enabled(SessionGrant::MediaSession, false, &disabled));
    assert!(!punch_enabled(SessionGrant::DiagnosticEcho, false, &enabled));
    assert!(!punch_enabled(SessionGrant::MediaSession, true, &enabled));
}

#[test]
fn punch_grant_response_binds_identity_deadline_relay_and_udp_endpoints() {
    let session = accepted_session();
    let mut valid = response();
    let grant = PunchGrant::from_response(
        &mut valid,
        &session,
        SESSION_ID,
        DEVICE_ID,
        1000,
        1001,
    )
    .unwrap();
    assert_eq!(grant.ticket.as_str(), TEST_TICKET);
    assert_eq!(grant.expires_at, 1020);
    assert_eq!(valid["ticket"], "");

    let mut cases = Vec::new();
    let mut wrong_session = response();
    wrong_session["session_id"] = json!("33333333333333333333333333333333");
    cases.push(wrong_session);
    let mut wrong_device = response();
    wrong_device["device_id"] = json!("44".repeat(32));
    cases.push(wrong_device);
    let mut relay = response();
    relay["relay_allowed"] = json!(true);
    cases.push(relay);
    let mut expired = response();
    expired["expires_at"] = json!(1001);
    cases.push(expired);
    let mut beyond_admission = response();
    beyond_admission["expires_at"] = json!(1101);
    cases.push(beyond_admission);
    let mut beyond_ticket_window = response();
    beyond_ticket_window["expires_at"] = json!(1032);
    cases.push(beyond_ticket_window);
    let mut no_endpoints = response();
    no_endpoints["udp_endpoints"] = json!([]);
    cases.push(no_endpoints);
    let mut too_many_endpoints = response();
    too_many_endpoints["udp_endpoints"] = json!([
        {"host":"a.example","port":3478,"transport":"udp"},
        {"host":"b.example","port":3478,"transport":"udp"},
        {"host":"c.example","port":3478,"transport":"udp"},
        {"host":"d.example","port":3478,"transport":"udp"},
        {"host":"e.example","port":3478,"transport":"udp"}
    ]);
    cases.push(too_many_endpoints);
    let mut bad_port = response();
    bad_port["udp_endpoints"][0]["port"] = json!(0);
    cases.push(bad_port);
    let mut bad_transport = response();
    bad_transport["udp_endpoints"][0]["transport"] = json!("tcp");
    cases.push(bad_transport);
    let mut bad_host = response();
    bad_host["udp_endpoints"][0]["host"] = json!("https://stun.example.invalid");
    cases.push(bad_host);
    let mut oversized_ticket = response();
    oversized_ticket["ticket"] = json!("x".repeat(514));
    cases.push(oversized_ticket);
    for mut value in cases {
        assert!(PunchGrant::from_response(
            &mut value,
            &session,
            SESSION_ID,
            DEVICE_ID,
            1000,
            1001
        )
        .is_err());
        assert_eq!(value["ticket"], "");
    }
}

#[test]
fn generated_probe_key_is_a_canonical_ed25519_public_key() {
    let encoded = new_probe_public_key().unwrap();
    let decoded = URL_SAFE_NO_PAD.decode(&encoded).unwrap();
    assert_eq!(decoded.len(), 32);
    assert_eq!(URL_SAFE_NO_PAD.encode(&decoded), encoded);
    let public: [u8; 32] = decoded.try_into().unwrap();
    assert!(ed25519_dalek::VerifyingKey::from_bytes(&public).is_ok());
}

#[test]
fn ticketed_probe_tries_next_endpoint_on_same_socket_and_caps_candidate_expiry() {
    let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
    let original_timeout = Duration::from_millis(432);
    socket.set_read_timeout(Some(original_timeout)).unwrap();
    let silent = UdpSocket::bind("127.0.0.1:0").unwrap();
    let responder = UdpSocket::bind("127.0.0.1:0").unwrap();
    responder
        .set_read_timeout(Some(Duration::from_secs(3)))
        .unwrap();
    let responder_address = responder.local_addr().unwrap();
    let client_address = socket.local_addr().unwrap();
    let mapped: SocketAddr = "198.51.100.7:45678".parse().unwrap();
    let fixture = thread::spawn(move || {
        let mut packet = [0; 1200];
        let (length, source) = responder.recv_from(&mut packet).unwrap();
        assert_eq!(source, client_address);
        assert_eq!(request_username(&packet[..length]), Some(TEST_TICKET.as_bytes()));
        let transaction_id: [u8; 12] = packet[8..20].try_into().unwrap();
        let response = ornova::stun::encode_binding_success(transaction_id, mapped);
        responder.send_to(&response, source).unwrap();
    });
    let grant = test_grant(vec![
        endpoint(silent.local_addr().unwrap()),
        endpoint(responder_address),
    ]);
    let mut values = vec![json!({
        "kind":"host",
        "address":"127.0.0.1",
        "port":client_address.port(),
        "expires_at":1050
    })];
    let clock = ServerClock::new(Instant::now(), 1000);
    append_ticketed_candidate(
        &mut values,
        &socket,
        client_address,
        &grant,
        1100,
        clock,
        &AtomicBool::new(false),
        &ornova::CancelHandle::new(),
    )
    .unwrap();
    fixture.join().unwrap();
    assert_eq!(values.len(), 2);
    assert_eq!(values[1]["kind"], "srflx");
    assert_eq!(values[1]["address"], "198.51.100.7");
    assert_eq!(values[1]["port"], 45678);
    assert!(values[1]["expires_at"].as_u64().unwrap() <= grant.expires_at);
    assert!(values[1]["expires_at"].as_u64().unwrap() <= 1100);
    assert_eq!(socket.read_timeout().unwrap(), Some(original_timeout));
}

#[test]
fn cancelled_ticketed_probe_restores_existing_socket_timeout() {
    let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
    let original_timeout = Duration::from_millis(432);
    socket.set_read_timeout(Some(original_timeout)).unwrap();
    let server = UdpSocket::bind("127.0.0.1:0").unwrap();
    server
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    let endpoint = endpoint(server.local_addr().unwrap());
    let host = socket.local_addr().unwrap();
    let grant = test_grant(vec![endpoint]);
    let cancel = ornova::CancelHandle::new();
    let signal = cancel.clone();
    let probe = thread::spawn(move || {
        let mut values = vec![json!({
            "kind":"host",
            "address":"127.0.0.1",
            "port":host.port(),
            "expires_at":1050
        })];
        let result = append_ticketed_candidate(
            &mut values,
            &socket,
            host,
            &grant,
            1100,
            ServerClock::new(Instant::now(), 1000),
            &AtomicBool::new(false),
            &signal,
        );
        assert_eq!(result.unwrap_err().code, "cancelled");
        assert_eq!(socket.read_timeout().unwrap(), Some(original_timeout));
    });
    let mut packet = [0; 1200];
    let (length, _) = server.recv_from(&mut packet).unwrap();
    assert_eq!(request_username(&packet[..length]), Some(TEST_TICKET.as_bytes()));
    cancel.cancel();
    probe.join().unwrap();
}

#[test]
fn failed_ticketed_probe_keeps_existing_candidates_and_restores_timeout() {
    let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
    let original_timeout = Duration::from_millis(432);
    socket.set_read_timeout(Some(original_timeout)).unwrap();
    let silent = UdpSocket::bind("127.0.0.1:0").unwrap();
    let host = socket.local_addr().unwrap();
    let grant = test_grant(vec![endpoint(silent.local_addr().unwrap())]);
    let mut values = vec![json!({
        "kind":"host",
        "address":"127.0.0.1",
        "port":host.port(),
        "expires_at":1050
    })];
    let old_values = values.clone();
    append_ticketed_candidate(
        &mut values,
        &socket,
        host,
        &grant,
        1100,
        ServerClock::new(Instant::now(), 1000),
        &AtomicBool::new(false),
        &ornova::CancelHandle::new(),
    )
    .unwrap();
    assert_eq!(values, old_values);
    assert_eq!(socket.read_timeout().unwrap(), Some(original_timeout));
}
