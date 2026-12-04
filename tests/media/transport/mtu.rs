// SPDX-License-Identifier: AGPL-3.0-only
use super::support::*;
use oreach_media_api::*;
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use std::{
    thread,
    time::{Duration, Instant},
};

fn production_requirements() -> DatagramRequirements {
    // 与当前Windows装配完全相同，禁止用512/1024的fixture替代。
    DatagramRequirements {
        video_overhead: 64,
        max_audio_payload: 1400,
        max_control_payload: 1400,
        requested_video_packet_size: 1024,
    }
}
#[test]
fn production_packet_budget_keeps_real_error_boundary() {
    assert!(production_requirements().negotiate(1410).is_ok());
    for size in [1162, 1362, 1409] {
        assert_eq!(
            production_requirements().negotiate(size).unwrap_err().code,
            MediaErrorCode::MtuUnsupported
        );
    }
}
#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn production_1400_packets_cross_all_proxy_channels() {
    cloud();
    let (host_session, client_session, id, hp, cp) = quic_pair();
    let (host_lease, host_guard) = lease(&id, &hp, Some(host_session.clone()));
    let (client_lease, client_guard) = lease(&id, &cp, Some(client_session.clone()));
    // new_quic自行等PMTU，且仍独占两个读者。
    let host = GameStreamProxy::new_quic(
        host_session.clone(),
        host_lease.clone(),
        production_requirements(),
    )
    .unwrap();
    let client = GameStreamProxy::new_quic(
        client_session.clone(),
        client_lease.clone(),
        production_requirements(),
    )
    .unwrap();
    assert!(host.mtu_plan().max_udp_payload >= 1400);
    assert!(client.mtu_plan().max_udp_payload >= 1400);
    let pair = Pair {
        host,
        client,
        host_lease,
        client_lease,
        host_guard,
        client_guard,
        host_session,
        client_session,
    };
    let endpoints = Endpoints::bind(37000);
    let base = endpoints.base;
    let (host_route, client_route, _) = pair.open(base, 73);
    let lengths = vec![0, 1320, 1400];
    let servers = endpoints.echo(true, lengths.clone());
    let clients = six_clients(base, true, lengths);
    for worker in clients.into_iter().chain(servers) {
        worker.join().unwrap();
    }
    run(pair.client.close(client_route)).unwrap();
    run(pair.host.close(host_route)).unwrap();
}
#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn pmtu_wait_is_revocable_and_does_not_take_readers() {
    cloud();
    let (host, client, id, hp, _) = quic_pair();
    let (lease, guard) = lease(&id, &hp, Some(host.clone()));
    let mut impossible = production_requirements();
    impossible.max_control_payload = 2000;
    let session = host.clone();
    let start = Instant::now();
    let pending = thread::spawn(move || GameStreamProxy::new_quic(session, lease, impossible));
    thread::sleep(Duration::from_millis(100));
    guard.cancel();
    assert_eq!(
        pending.join().unwrap().err().unwrap().code,
        MediaErrorCode::Unauthorized
    );
    assert!(start.elapsed() < Duration::from_secs(2));
    // 探测等待不拿走读者，失败后仍可由原所有者接管。
    let _accept = host.take_acceptor().unwrap();
    let _packets = host.take_datagrams().unwrap();
    client.close().unwrap();
    host.close().unwrap();
}

#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn pmtu_unavailable_returns_bounded_error_with_actual_limit() {
    cloud();
    let (host, client, id, hp, _) = quic_pair();
    let (lease, _) = lease(&id, &hp, Some(host.clone()));
    let mut impossible = production_requirements();
    impossible.max_control_payload = 2000;
    let start = Instant::now();
    let err = GameStreamProxy::new_quic(host.clone(), lease, impossible)
        .err()
        .unwrap();
    assert_eq!(err.code, MediaErrorCode::MtuUnsupported);
    assert!(err.detail.contains("control UDP上界=2000"));
    assert!(err.detail.contains("DATAGRAM上限=1414"));
    assert!(start.elapsed() >= Duration::from_secs(5));
    assert!(start.elapsed() < Duration::from_secs(8));
    let _accept = host.take_acceptor().unwrap();
    let _packets = host.take_datagrams().unwrap();
    client.close().unwrap();
    host.close().unwrap();
}
