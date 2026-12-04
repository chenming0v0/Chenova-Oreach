// SPDX-License-Identifier: AGPL-3.0-only
#[path = "mtu.rs"]
mod mtu;
mod quic_faults;
mod quic_path;
mod support;
use oreach_media_api::*;
use std::{
    io::Write,
    net::{TcpListener, TcpStream, UdpSocket},
    thread,
    time::{Duration, Instant},
};
use support::*;

#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn six_channels_fin_boundaries_mtu_and_port_ownership() {
    cloud();
    let endpoints = Endpoints::bind(25000);
    let base = endpoints.base;
    let pair = Pair::new();
    let (host, client, events) = pair.open(base, 1);
    // 管理端口始终可由其他服务绑定，媒体代理只占六端口。
    let management = TcpListener::bind(("127.0.0.2", base + 1)).unwrap();
    assert!(TcpListener::bind(("127.0.0.2", base)).is_err());
    assert!(UdpSocket::bind(("127.0.0.2", base + 9)).is_err());
    let lengths = vec![
        0,
        1,
        7,
        64,
        511,
        1024,
        // 回环包需同时满足两端发送计划；非对称方向的完整边界另有真实路径回归。
        pair.client
            .mtu_plan()
            .max_udp_payload
            .min(pair.host.mtu_plan().max_udp_payload),
    ];
    let servers = endpoints.echo(true, lengths.clone());
    let clients = six_clients(base, true, lengths);
    let mut completed = true;
    for worker in clients.into_iter().chain(servers) {
        completed &= worker.join().is_ok();
    }
    let errors = events.0.lock().unwrap();
    assert!(
        completed && errors.is_empty(),
        "六通道失败: host_mtu={:?}, client_mtu={:?}, errors={:?}",
        pair.host.mtu_plan(),
        pair.client.mtu_plan(),
        *errors
    );
    drop(errors);
    host.validate().unwrap();
    client.validate().unwrap();
    assert!(pair
        .client
        .statistics(&client)
        .unwrap()
        .forwarded
        .iter()
        .all(|&n| n >= 7));
    let start = Instant::now();
    run(pair.client.close(client.clone())).unwrap();
    run(pair.host.close(host)).unwrap();
    assert!(start.elapsed() < Duration::from_secs(2));
    assert!(client.validate().is_err());
    drop(management);
    TcpListener::bind(("127.0.0.2", base)).unwrap();
    UdpSocket::bind(("127.0.0.2", base + 9)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn conflict_rolls_back_whole_group_and_lease_revocation_releases_ports() {
    cloud();
    let pair = Pair::new();
    let endpoints = Endpoints::bind(27000);
    let base = endpoints.base;
    let occupied = UdpSocket::bind(("127.0.0.2", base + 11)).unwrap();
    let (op, _) = operation();
    let request = request(
        &pair.client_lease,
        MediaRole::Client,
        RouteKind::Quic,
        "127.0.0.2",
        base,
        2,
    );
    let result = run(pair.client.open(pair.client_lease.clone(), request, op));
    assert_eq!(result.err().unwrap().code, MediaErrorCode::PortInUse);
    TcpListener::bind(("127.0.0.2", base)).unwrap();
    UdpSocket::bind(("127.0.0.2", base + 9)).unwrap();
    drop(occupied);
    let (host, client, _) = pair.open(base, 3);
    pair.client_guard.cancel();
    let deadline = Instant::now() + Duration::from_secs(1);
    while client.validate().is_ok() {
        assert!(Instant::now() < deadline);
        thread::yield_now();
    }
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
    for p in &ports(base)[..3] {
        TcpListener::bind(("127.0.0.2", *p)).unwrap();
    }
    for p in &ports(base)[3..] {
        UdpSocket::bind(("127.0.0.2", *p)).unwrap();
    }
}

#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn oversize_is_terminal_and_records_actual_length() {
    cloud();
    let endpoints = Endpoints::bind(29000);
    let base = endpoints.base;
    let pair = Pair::new();
    let (host, client, events) = pair.open(base, 4);
    let len = pair.client.mtu_plan().max_udp_payload + 1;
    UdpSocket::bind("127.0.0.1:0")
        .unwrap()
        .send_to(&vec![0; len], ("127.0.0.2", base + 9))
        .unwrap();
    let deadline = Instant::now() + Duration::from_secs(2);
    loop {
        if let Some(err) = events
            .0
            .lock()
            .unwrap()
            .iter()
            .find(|e| e.code == MediaErrorCode::MtuUnsupported)
        {
            assert!(err.detail.contains(&format!("captured_udp={len}")));
            break;
        }
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(5));
    }
    assert_eq!(pair.client.statistics(&client).unwrap().oversize[0], 1);
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn route_ids_source_mappings_and_old_generation_are_isolated() {
    cloud();
    let pair = Pair::new();
    let a = Endpoints::bind(31000);
    let b = Endpoints::bind(33000);
    let (ha, ca, _) = pair.open(a.base, 11);
    let (hb, cb, _) = pair.open(b.base, 12);
    for (endpoint, marker) in [(&a, 41u8), (&b, 42u8)] {
        let source = UdpSocket::bind("127.0.0.1:0").unwrap();
        source.set_read_timeout(Some(BUDGET)).unwrap();
        source
            .send_to(&[marker, 0], ("127.0.0.2", endpoint.base + 9))
            .unwrap();
        let mut buf = [0; 128];
        let (n, from) = endpoint.udp[0].recv_from(&mut buf).unwrap();
        assert_eq!(&buf[..n], &[marker, 0]);
        endpoint.udp[0].send_to(&buf[..n], from).unwrap();
        let (n, _) = source.recv_from(&mut buf).unwrap();
        assert_eq!(&buf[..n], &[marker, 0]);
        // 同一会话第二个临时源不能窃取回包映射。
        let other = UdpSocket::bind("127.0.0.1:0").unwrap();
        other
            .send_to(b"steal", ("127.0.0.2", endpoint.base + 9))
            .unwrap();
        endpoint.udp[0]
            .set_read_timeout(Some(Duration::from_millis(150)))
            .unwrap();
        assert!(endpoint.udp[0].recv_from(&mut buf).is_err());
    }
    let mut stream = pair.client_session.open_bi(BUDGET).unwrap();
    let invalid = serde_json::to_vec(&TcpRouteHeader {
        schema_version: SchemaVersion,
        media_id: WireMediaId(nz(11)),
        generation: Generation(nz(999)),
        channel: MediaChannel::Http,
    })
    .unwrap();
    let mut bytes = (invalid.len() as u32).to_be_bytes().to_vec();
    bytes.extend(invalid);
    stream.write(&bytes).unwrap();
    stream.finish().unwrap();
    assert!(stream.read(BUDGET).is_err());
    a.tcp[0].set_nonblocking(true).unwrap();
    assert!(a.tcp[0].accept().is_err());
    run(pair.client.close(ca)).unwrap();
    run(pair.host.close(ha)).unwrap();
    // 旧wire ID不可重开；仍有效的另一条route不受影响。
    let (op, _) = operation();
    assert_eq!(
        run(pair.client.open(
            pair.client_lease.clone(),
            request(
                &pair.client_lease,
                MediaRole::Client,
                RouteKind::Quic,
                "127.0.0.2",
                a.base,
                11
            ),
            op
        ))
        .err()
        .unwrap()
        .code,
        MediaErrorCode::StaleGeneration
    );
    cb.validate().unwrap();
    hb.validate().unwrap();
    run(pair.client.close(cb)).unwrap();
    run(pair.host.close(hb)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行真实QUIC双端"]
fn cancellation_breaks_tcp_backpressure_and_does_not_close_media_session() {
    cloud();
    let endpoints = Endpoints::bind(35000);
    let base = endpoints.base;
    let pair = Pair::new();
    let (host, client, _) = pair.open(base, 30);
    let mut stream = TcpStream::connect(("127.0.0.2", base)).unwrap();
    stream
        .set_write_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    let writer = thread::spawn(move || {
        let bytes = [7u8; 16384];
        for _ in 0..2048 {
            if stream.write_all(&bytes).is_err() {
                return;
            }
        }
    });
    thread::sleep(Duration::from_millis(100));
    let start = Instant::now();
    client.cancel();
    run(pair.client.close(client)).unwrap();
    writer.join().unwrap();
    assert!(start.elapsed() < Duration::from_secs(2));
    assert!(!pair.client_session.is_closed());
    run(pair.host.close(host)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行两个独立认证会话"]
fn authenticated_sessions_reusing_wire_number_remain_isolated() {
    cloud();
    let first = Pair::new();
    let second = Pair::new();
    let a = Endpoints::bind(41000);
    let b = Endpoints::bind(43000);
    let (ha, ca, _) = first.open(a.base, 1);
    let (hb, cb, _) = second.open(b.base, 1);
    let mut packet = vec![1, 3];
    packet.extend(1u64.to_be_bytes());
    packet.extend([0, 77, 0]);
    second.client_session.send_datagram(&packet).unwrap();
    let mut buffer = [0; 128];
    let (n, source_b) = b.udp[0].recv_from(&mut buffer).unwrap();
    assert_eq!(&buffer[..n], &[0, 77, 0]);
    a.udp[0]
        .set_read_timeout(Some(Duration::from_millis(150)))
        .unwrap();
    assert!(a.udp[0].recv_from(&mut buffer).is_err());
    first.client_session.send_datagram(&packet).unwrap();
    a.udp[0].set_read_timeout(Some(BUDGET)).unwrap();
    let (_, source_a) = a.udp[0].recv_from(&mut buffer).unwrap();
    assert_ne!(source_a, source_b);
    run(first.client.close(ca)).unwrap();
    run(first.host.close(ha)).unwrap();
    second.client_session.send_datagram(&packet).unwrap();
    assert_eq!(b.udp[0].recv_from(&mut buffer).unwrap().1, source_b);
    cb.validate().unwrap();
    run(second.client.close(cb)).unwrap();
    run(second.host.close(hb)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行关闭状态回归"]
fn shutdown_is_final_and_rejects_later_open() {
    cloud();
    let pair = Pair::new();
    run(pair.client.shutdown()).unwrap();
    let (op, _) = operation();
    let result = run(pair.client.open(
        pair.client_lease.clone(),
        request(
            &pair.client_lease,
            MediaRole::Client,
            RouteKind::Quic,
            "127.0.0.2",
            45000,
            100,
        ),
        op,
    ));
    assert_eq!(result.err().unwrap().code, MediaErrorCode::Cancelled);
    TcpListener::bind(("127.0.0.2", 45000)).unwrap();
}
