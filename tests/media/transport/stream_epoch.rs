// SPDX-License-Identifier: AGPL-3.0-only
mod support;
mod stream_epoch_support;
mod stream_epoch_tailnet;
mod stream_packet_bounds;
use oreach_media_api::*;
use oreach_media_transport::GameStreamProxy;
use std::{
    sync::{Arc, Barrier},
    thread,
    time::{Duration, Instant},
};
use stream_epoch_support::*;
use support::*;

#[test]
fn v2_fixed_packet_mtu_uses_eighteen_bytes_without_shrinking() {
    let requirements = requirements();
    assert_eq!(requirements.negotiate(1090).unwrap().video_packet_size, 1008);
    assert_eq!(requirements.negotiate_for(1105, StreamControlProfile::StreamV2).unwrap_err().code, MediaErrorCode::MtuUnsupported);
    let plan = requirements.negotiate_for(1106, StreamControlProfile::StreamV2).unwrap();
    assert_eq!((plan.max_udp_payload, plan.video_packet_size), (1088, 1024));
    // 保留旧通用1400/1400声明的反例，独立于当前生产上界。
    let mut generic = requirements;
    generic.max_audio_payload = 1400;
    generic.max_control_payload = 1400;
    assert!(generic.negotiate(1410).is_ok());
    assert_eq!(generic.negotiate_for(1414, StreamControlProfile::StreamV2).unwrap_err().code, MediaErrorCode::MtuUnsupported);
    assert!(generic.negotiate_for(1418, StreamControlProfile::StreamV2).is_ok());
}

#[test]
fn production_fixed_packet_v1_budget() {
    let requirements = stream_packet_bounds::production_requirements();
    assert_eq!(
        requirements.negotiate(1329).unwrap_err().code,
        MediaErrorCode::MtuUnsupported
    );
    let plan = requirements.negotiate(1330).unwrap();
    assert_eq!((plan.max_udp_payload, plan.video_packet_size), (1320, 1024));
}

#[test]
fn production_fixed_packet_v2_budget() {
    let requirements = stream_packet_bounds::production_requirements();
    assert_eq!(
        requirements.negotiate_for(1337, StreamControlProfile::StreamV2).unwrap_err().code,
        MediaErrorCode::MtuUnsupported
    );
    for (capacity, payload) in [(1338, 1320), (1414, 1396)] {
        let plan = requirements.negotiate_for(capacity, StreamControlProfile::StreamV2).unwrap();
        assert_eq!((plan.max_udp_payload, plan.video_packet_size), (payload, 1024));
    }
}

#[test]
#[ignore = "仅真正云端执行同lease双切及六通道socket"]
fn quic_same_lease_two_switches_new_sources_fixed_ports_and_single_reader() {
    cloud();
    let (pair, epoch_events) = pair();
    let endpoints = Endpoints::bind(21000);
    let (host, client, events) = pair.open(endpoints.base, 411);
    let descriptor = client.descriptor().clone();
    let mut previous = None;
    let mut retained_native = Vec::new();
    for revision in 1..=3 {
        assert!(pair.client.supported(&client));
        assert_eq!(client.descriptor(), &descriptor);
        assert_eq!(pair.client.check_stream_mtu(&client).unwrap().video_packet_size, 1024);
        assert!(pair.client_session.take_acceptor().is_err());
        assert!(pair.client_session.take_datagrams().is_err());
        assert!(pair.host_session.take_acceptor().is_err());
        assert!(pair.host_session.take_datagrams().is_err());
        fixed_ports(endpoints.base);
        let mut sources = Vec::new();
        for (index, endpoint) in endpoints.udp.iter().enumerate() {
            let source = native();
            let port = ports(endpoints.base)[index + 3];
            let host_source = exchange(&source, endpoint, port, &[revision as u8, index as u8]);
            if index == 0 {
                if let Some(old) = previous { assert_ne!(host_source, old, "host新端口不能立即复用旧端口"); }
                previous = Some(host_source);
            }
            let len = pair.client.mtu_plan().max_udp_payload.min(pair.host.mtu_plan().max_udp_payload);
            exchange(&source, endpoint, port, &vec![revision as u8; len]);
            sources.push(source);
        }
        let mut connections = Vec::new();
        for channel in 0..3 { connections.push(connected_tcp(&endpoints, channel)); }
        for (c, h) in &mut connections { retire_native_tcp(c, h); }
        if revision < 3 {
            let cp = run(pair.client.quiesce(client.clone(), nz(revision))).unwrap();
            let hp = run(pair.host.quiesce(host.clone(), nz(revision))).unwrap();
            for (c, h) in connections { closed_tcp(c); closed_tcp(h); }
            fixed_ports(endpoints.base);
            assert!(std::net::UdpSocket::bind(previous.unwrap()).is_err());
            client.validate().unwrap();
            host.validate().unwrap();
            // 旧native已停止；模拟停转发后仍残留于固定loopback socket的数据。
            sources[0].send_to(b"old-buffered", ("127.0.0.2", endpoints.base + 9)).unwrap();
            run(pair.host.activate(host.clone(), hp, key(&host, revision + 1))).unwrap();
            run(pair.client.activate(client.clone(), cp, key(&client, revision + 1))).unwrap();
            // 旧封套即使来自同认证会话也不得交给新epoch。
            pair.client_session.send_datagram(&packet(411, revision, 3, b"late-old")).unwrap();
            pair.host_session.send_datagram(&packet(411, revision, 3, b"late-old")).unwrap();
            quiet_udp(&endpoints.udp[0]);
            quiet_udp(&sources[0]);
        } else {
            run(pair.client.close(client.clone())).unwrap();
            run(pair.host.close(host.clone())).unwrap();
            for (c, h) in connections { closed_tcp(c); closed_tcp(h); }
        }
        retained_native.extend(sources);
    }
    assert!(client.validate().is_err());
    assert!(!pair.client.supported(&client));
    released_ports(endpoints.base);
    assert!(!pair.client_session.is_closed());
    assert!(!pair.host_session.is_closed());
    assert!(events.0.lock().unwrap().is_empty());
    assert!(epoch_events.0.lock().unwrap().iter().all(|(key, _, _)| key.revision.get() <= 3));
}

#[test]
#[ignore = "仅真正云端执行一次性proof及墓碑回归"]
fn quic_proofs_are_bound_current_and_cannot_revive_close() {
    cloud();
    let (pair, _) = pair();
    let a = Endpoints::bind(23000);
    let b = Endpoints::bind(25000);
    let (ha, ca, _) = pair.open(a.base, 412);
    let (hb, cb, _) = pair.open(b.base, 413);
    assert_eq!(run(pair.client.quiesce(ca.clone(), nz(2))).err().unwrap().code, MediaErrorCode::StaleGeneration);
    // 即使外部误构造after_join，活动route也没有可消费的quiescent状态。
    let unjoined = RouteQuiescent::after_join(ca.clone(), nz(1)).unwrap();
    assert!(run(pair.client.activate(ca.clone(), unjoined, key(&ca, 2))).is_err());
    let proof_a = run(pair.client.quiesce(ca.clone(), nz(1))).unwrap();
    let proof_b = run(pair.client.quiesce(cb.clone(), nz(1))).unwrap();
    assert!(run(pair.client.quiesce(ca.clone(), nz(1))).is_err());
    assert!(run(pair.client.activate(cb.clone(), proof_a, key(&cb, 2))).is_err());
    run(pair.client.activate(cb.clone(), proof_b, key(&cb, 2))).unwrap();
    let stale = RouteQuiescent::after_join(cb.clone(), nz(1)).unwrap();
    let current = run(pair.client.quiesce(cb.clone(), nz(2))).unwrap();
    assert!(run(pair.client.activate(cb.clone(), stale, key(&cb, 3))).is_err());
    run(pair.client.activate(cb.clone(), current, key(&cb, 3))).unwrap();
    let closing = run(pair.client.quiesce(cb.clone(), nz(3))).unwrap();
    run(pair.client.close(cb.clone())).unwrap();
    assert!(run(pair.client.activate(cb.clone(), closing, key(&cb, 4))).is_err());
    let (operation, _) = operation();
    assert_eq!(run(pair.client.open(pair.client_lease.clone(), request(&pair.client_lease, MediaRole::Client, RouteKind::Quic, "127.0.0.2", b.base, 413), operation)).err().unwrap().code, MediaErrorCode::StaleGeneration);
    run(pair.client.close(ca)).unwrap();
    run(pair.host.close(ha)).unwrap();
    run(pair.host.close(hb)).unwrap();
    released_ports(a.base);
    released_ports(b.base);
}

#[test]
#[ignore = "仅真正云端执行停止和activate竞争"]
fn quic_close_and_revocation_win_activation_races() {
    cloud();
    let (pair, _) = pair();
    let endpoints = Endpoints::bind(27000);
    for wire in 420..424 {
        let (host, client, _) = pair.open(endpoints.base, wire);
        let proof = run(pair.client.quiesce(client.clone(), nz(1))).unwrap();
        let gate = Arc::new(Barrier::new(2));
        thread::scope(|scope| {
            let gate_copy = gate.clone();
            let route = client.clone();
            let proxy = &pair.client;
            let activation = scope.spawn(move || {
                gate_copy.wait();
                run(proxy.activate(route.clone(), proof, key(&route, 2)))
            });
            gate.wait();
            // close先同步锁存不可复位stop；后台join与activate共用生命周期闸门。
            run(pair.client.close(client.clone())).unwrap();
            let _ = activation.join().unwrap();
        });
        assert!(client.validate().is_err());
        assert!(!pair.client.supported(&client));
        released_ports(endpoints.base);
        run(pair.host.close(host)).unwrap();
    }
    let (host, client, _) = pair.open(endpoints.base, 425);
    let gate = Arc::new(Barrier::new(2));
    thread::scope(|scope| {
        let route = client.clone();
        let proxy = &pair.client;
        let gate_copy = gate.clone();
        let draining = scope.spawn(move || {
            gate_copy.wait();
            run(proxy.quiesce(route, nz(1)))
        });
        gate.wait();
        run(pair.client.close(client.clone())).unwrap();
        if let Ok(proof) = draining.join().unwrap() {
            assert!(run(pair.client.activate(client.clone(), proof, key(&client, 2))).is_err());
        }
    });
    assert!(client.validate().is_err());
    run(pair.host.close(host)).unwrap();
    released_ports(endpoints.base);
    let (host, client, _) = pair.open(endpoints.base, 424);
    let proof = run(pair.client.quiesce(client.clone(), nz(1))).unwrap();
    pair.client_guard.cancel();
    assert!(run(pair.client.activate(client.clone(), proof, key(&client, 2))).is_err());
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
    released_ports(endpoints.base);
}

#[test]
#[ignore = "仅真正云端执行严格v2头和迟到流"]
fn quic_strict_headers_and_wrong_epoch_never_connect_host() {
    cloud();
    let (pair, _) = pair();
    let endpoints = Endpoints::bind(29000);
    let (host, client, _) = pair.open(endpoints.base, 430);
    let proof = run(pair.host.quiesce(host.clone(), nz(1))).unwrap();
    run(pair.host.activate(host.clone(), proof, key(&host, 2))).unwrap();
    endpoints.tcp[2].set_nonblocking(true).unwrap();
    let good = serde_json::json!({"schema_version":2,"media_id":430,"generation":1,"stream_revision":2,"channel":"rtsp"});
    let mut bad = Vec::new();
    for (field, value) in [("schema_version", serde_json::json!(1)), ("stream_revision", serde_json::json!(1)), ("generation", serde_json::json!(9)), ("media_id", serde_json::json!(431)), ("extra", serde_json::json!(true))] {
        let mut value_copy = good.clone();
        value_copy[field] = value;
        bad.push(value_copy.to_string());
    }
    let mut missing = good.clone();
    missing.as_object_mut().unwrap().remove("stream_revision");
    bad.push(missing.to_string());
    bad.push("{\"schema_version\":2,\"media_id\":430,\"generation\":1,\"stream_revision\":2,\"stream_revision\":2,\"channel\":\"rtsp\"}".into());
    for json in bad {
        let mut stream = pair.client_session.open_bi(BUDGET).unwrap();
        let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
        bytes.extend(json.as_bytes());
        stream.write(&bytes).unwrap();
        let result = stream.read(BUDGET);
        assert!(!matches!(result, Err(ornova::Error::Timeout)), "无效头连接未结束");
        assert!(endpoints.tcp[2].accept().is_err());
    }
    let json = good.to_string();
    let mut stream = pair.client_session.open_bi(BUDGET).unwrap();
    let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
    bytes.extend(json.as_bytes());
    bytes.extend(b"valid");
    stream.write(&bytes[..2]).unwrap();
    stream.write(&bytes[2..]).unwrap();
    let mut local = accept(&endpoints.tcp[2]);
    use std::io::Read;
    let mut pending = [0; 5];
    local.read_exact(&mut pending).unwrap();
    assert_eq!(&pending, b"valid");
    run(pair.host.close(host)).unwrap();
    run(pair.client.close(client)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行Legacy默认兼容"]
fn quic_legacy_default_keeps_wire_v1_and_rejects_stream_control() {
    cloud();
    let pair = Pair::new();
    let endpoints = Endpoints::bind(31000);
    let (host, client, _) = pair.open(endpoints.base, 440);
    assert!(!pair.client.supported(&client));
    assert_eq!(run(pair.client.quiesce(client.clone(), nz(1))).err().unwrap().code, MediaErrorCode::Unsupported);
    pair.client_session.send_datagram(&packet(440, 1, 3, b"v2-rejected")).unwrap();
    quiet_udp(&endpoints.udp[0]);
    exchange(&native(), &endpoints.udp[0], endpoints.base + 9, b"legacy-still-live");
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
}

#[test]
#[ignore = "仅真正云端执行连接事件代次与会话故障"]
fn quic_connection_events_keep_original_key_and_session_failure_is_terminal() {
    cloud();
    let (pair, epoch_events) = pair();
    let endpoints = Endpoints::bind(33000);
    let (host, client, events) = pair.open(endpoints.base, 450);
    // 独立QUIC媒体流执行显式reset，避免把正常FIN误当作连接错误。
    let mut stream = pair.client_session.open_bi(BUDGET).unwrap();
    let json = serde_json::json!({"schema_version":2,"media_id":450,"generation":1,"stream_revision":1,"channel":"rtsp"}).to_string();
    let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
    bytes.extend(json.as_bytes());
    stream.write(&bytes).unwrap();
    let mut remote = accept(&endpoints.tcp[2]);
    use std::io::Write;
    remote.write_all(b"connected").unwrap();
    let mut response = Vec::new();
    while response.len() < 9 { response.extend(stream.read(BUDGET).unwrap().unwrap()); }
    assert_eq!(response, b"connected");
    stream.cancel();
    let deadline = Instant::now() + BUDGET;
    while epoch_events.0.lock().unwrap().is_empty() {
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(10));
    }
    assert!(epoch_events.0.lock().unwrap().iter().all(|(key, _, _)| key.revision == nz(1) && key.request_id.is_none()));
    pair.client_session.close().unwrap();
    let deadline = Instant::now() + BUDGET;
    while host.validate().is_ok() {
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(10));
    }
    assert!(!pair.host.supported(&host));
    assert!(run(pair.host.quiesce(host.clone(), nz(1))).is_err());
    run(pair.host.close(host)).unwrap();
    run(pair.client.close(client)).unwrap();
    // 断线会先撤销真实lease或发出session事件；两者都不能变成新epoch。
    assert!(pair.host_lease.validate().is_err() || !events.0.lock().unwrap().is_empty());
}

#[test]
#[ignore = "仅真正云端执行manager已分离控制读者入口"]
fn quic_owned_readers_constructor_reuses_dispatcher_after_switch() {
    cloud();
    let (host_session, client_session, id, hp, _) = quic_pair();
    let (lease, _) = lease(&id, &hp, Some(host_session.clone()));
    let events = Arc::new(EpochEvents::default());
    let acceptor = host_session.take_acceptor().unwrap();
    let datagrams = host_session.take_datagrams().unwrap();
    let proxy = GameStreamProxy::new_quic_readers_with_stream_control(host_session.clone(), lease.clone(), requirements(), acceptor, datagrams, config(&events)).unwrap();
    let endpoints = Endpoints::bind(35000);
    let (operation, _) = operation();
    let route = run(proxy.open(lease.clone(), request(&lease, MediaRole::Host, RouteKind::Quic, "127.0.0.1", endpoints.base, 460), operation)).unwrap();
    for revision in 1..=3 {
        client_session.send_datagram(&packet(460, revision, 3, &[revision as u8])).unwrap();
        let mut bytes = [0; 8];
        assert_eq!(endpoints.udp[0].recv_from(&mut bytes).unwrap().0, 1);
        assert_eq!(bytes[0], revision as u8);
        if revision < 3 {
            let proof = run(proxy.quiesce(route.clone(), nz(revision))).unwrap();
            run(proxy.activate(route.clone(), proof, key(&route, revision + 1))).unwrap();
        }
    }
    assert!(host_session.take_datagrams().is_err());
    run(proxy.close(route)).unwrap();
    run(proxy.shutdown()).unwrap();
    client_session.close().unwrap();
    host_session.close().unwrap();
}

#[test]
#[ignore = "仅真正云端执行host本地连接失败"]
fn quic_real_host_io_failure_remains_session_terminal() {
    cloud();
    let (pair, _) = pair();
    let mut endpoints = Endpoints::bind(43000);
    let (host, client, events) = pair.open(endpoints.base, 499);
    drop(endpoints.tcp.remove(2));
    let mut stream = pair.client_session.open_bi(BUDGET).unwrap();
    let json = serde_json::json!({"schema_version":2,"media_id":499,"generation":1,"stream_revision":1,"channel":"rtsp"}).to_string();
    let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
    bytes.extend(json.as_bytes());
    stream.write(&bytes).unwrap();
    let deadline = Instant::now() + BUDGET;
    while events.0.lock().unwrap().is_empty() {
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(events.0.lock().unwrap()[0].code, MediaErrorCode::Io);
    assert!(host.validate().is_err());
    assert!(!pair.host.supported(&host));
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
}
