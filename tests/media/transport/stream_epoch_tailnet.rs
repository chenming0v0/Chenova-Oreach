// SPDX-License-Identifier: AGPL-3.0-only
use super::{stream_epoch_support::*, support::*};
use oreach_media_api::*;
use oreach_media_transport::{GameStreamProxy, TailnetBinding};
use oreach_tunnel::{Config, Node, Socket, TunnelEngine};
use std::{
    net::IpAddr,
    path::PathBuf,
    sync::Arc,
    thread,
    time::{Duration, Instant},
};

pub(crate) fn nodes() -> (Node, Node, TailnetBinding, TailnetBinding) {
    cloud();
    let runtime = TunnelEngine::load(PathBuf::from(
        std::env::var_os("OREACH_TSNET_TEST_LIBRARY").expect("必须提供真实42动态库"),
    ))
    .unwrap();
    let control = std::env::var("OREACH_TSNET_TEST_CONTROL").expect("必须提供官方testcontrol实例");
    let key = zeroize::Zeroizing::new(std::env::var("OREACH_TSNET_TEST_AUTH_KEY").unwrap());
    let root = PathBuf::from(std::env::var_os("RUNNER_TEMP").unwrap()).join(format!(
        "route57-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    std::fs::create_dir_all(&root).unwrap();
    let create = |name: &str| {
        let node = runtime
            .create(&Config {
                state_dir: root.join(name).to_string_lossy().into_owned(),
                hostname: name.into(),
                control_url: Some(control.clone()),
            })
            .unwrap();
        node.start(10000, None).unwrap();
        node.login_auth_key(&key, 10000, None).unwrap();
        node
    };
    let host = create("route-host");
    let client = create("route-client");
    let deadline = Instant::now() + Duration::from_secs(45);
    let (h, c, hp, cp) = loop {
        let h = host.snapshot(1000).unwrap();
        let c = client.snapshot(1000).unwrap();
        let hp = h
            .peers
            .iter()
            .find(|p| p.addresses.iter().any(|ip| c.local_addresses.contains(ip)))
            .cloned();
        let cp = c
            .peers
            .iter()
            .find(|p| p.addresses.iter().any(|ip| h.local_addresses.contains(ip)))
            .cloned();
        if let (Some(hp), Some(cp)) = (hp, cp) {
            break (h, c, hp, cp);
        }
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(50));
    };
    let ip4 = |list: &[String]| {
        list.iter()
            .filter_map(|s| s.parse::<IpAddr>().ok())
            .find(IpAddr::is_ipv4)
            .unwrap()
    };
    let hb = TailnetBinding {
        runtime: runtime.clone(),
        node: host.clone(),
        peer_id: hp.id,
        peer_ip: ip4(&c.local_addresses),
        local_ip: ip4(&h.local_addresses),
        max_datagram_size: 1200,
        video: Default::default(),
    };
    let cb = TailnetBinding {
        runtime: runtime.clone(),
        node: client.clone(),
        peer_id: cp.id,
        peer_ip: ip4(&h.local_addresses),
        local_ip: ip4(&c.local_addresses),
        max_datagram_size: 1200,
        video: Default::default(),
    };
    (host, client, hb, cb)
}

fn open(proxy: &GameStreamProxy, lease: &Arc<SessionLease>, role: MediaRole, base: u16, wire: u64) -> (Arc<RouteLease>, Arc<Events>) {
    let (operation, events) = operation();
    let ip = if role == MediaRole::Host { "127.0.0.1" } else { "127.0.0.2" };
    (run(proxy.open(lease.clone(), request(lease, role, RouteKind::Tailnet, ip, base, wire), operation)).unwrap(), events)
}
fn dial(binding: &TailnetBinding, port: u16) -> Socket {
    binding.node.dial("udp", &binding.peer_id, Some(&binding.peer_ip.to_string()), port, 3000, None).unwrap()
}
fn reply(socket: &Socket, expected: &[u8]) {
    let mut buffer = [0u8; 65536];
    let value = socket.read(&mut buffer, BUDGET.as_millis() as u32, None).unwrap();
    assert_eq!(&buffer[..value.count], expected);
}

#[test]
#[ignore = "仅真正云端执行Tailnet新native与固定端口双切"]
fn tailnet_same_lease_two_switches_keep_ports_and_mtu18() {
    let (hn, cn, hb, cb) = nodes();
    let (hl, _) = lease("route-epoch-tailnet-411", &hb.peer_id, None);
    let (cl, _) = lease("route-epoch-tailnet-411", &cb.peer_id, None);
    let epoch_events = Arc::new(EpochEvents::default());
    let host = GameStreamProxy::new_tailnet_with_stream_control(hb, hl.clone(), requirements(), config(&epoch_events)).unwrap();
    let client = GameStreamProxy::new_tailnet_with_stream_control(cb, cl.clone(), requirements(), config(&epoch_events)).unwrap();
    assert_eq!(client.mtu_plan().max_udp_payload, 1182);
    let endpoints = Endpoints::bind(37000);
    let (hr, he) = open(&host, &hl, MediaRole::Host, endpoints.base, 470);
    let (cr, ce) = open(&client, &cl, MediaRole::Client, endpoints.base, 470);
    let mut previous = None;
    let mut retained = Vec::new();
    for revision in 1..=3 {
        fixed_ports(endpoints.base);
        assert_eq!(client.check_stream_mtu(&cr).unwrap().max_udp_payload, 1182);
        let mut sources = Vec::new();
        for (index, endpoint) in endpoints.udp.iter().enumerate() {
            let source = native();
            let from = exchange(&source, endpoint, ports(endpoints.base)[index + 3], &vec![revision as u8; 1182]);
            if index == 0 {
                if let Some(old) = previous { assert_ne!(from, old); }
                previous = Some(from);
            }
            sources.push(source);
        }
        let (mut c, mut h) = connected_tcp(&endpoints, 2);
        retire_native_tcp(&mut c, &mut h);
        if revision < 3 {
            let cp = run(client.quiesce(cr.clone(), nz(revision))).unwrap();
            let hp = run(host.quiesce(hr.clone(), nz(revision))).unwrap();
            closed_tcp(c);
            closed_tcp(h);
            sources[0].send_to(b"old-buffered", ("127.0.0.2", endpoints.base + 9)).unwrap();
            run(host.activate(hr.clone(), hp, key(&hr, revision + 1))).unwrap();
            run(client.activate(cr.clone(), cp, key(&cr, revision + 1))).unwrap();
            quiet_udp(&endpoints.udp[0]);
        } else {
            run(client.close(cr.clone())).unwrap();
            run(host.close(hr.clone())).unwrap();
            closed_tcp(c);
            closed_tcp(h);
        }
        retained.extend(sources);
    }
    assert!(he.0.lock().unwrap().is_empty());
    assert!(ce.0.lock().unwrap().is_empty());
    released_ports(endpoints.base);
    run(client.shutdown()).unwrap();
    run(host.shutdown()).unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
}

#[test]
#[ignore = "仅真正云端执行Tailnet正确epoch才更新peer映射"]
fn tailnet_stale_packet_cannot_capture_new_peer_port() {
    let (hn, cn, hb, cb) = nodes();
    let (hl, _) = lease("route-epoch-map-411", &hb.peer_id, None);
    let epoch_events = Arc::new(EpochEvents::default());
    let host = GameStreamProxy::new_tailnet_with_stream_control(hb, hl.clone(), requirements(), config(&epoch_events)).unwrap();
    let endpoints = Endpoints::bind(39000);
    let (route, events) = open(&host, &hl, MediaRole::Host, endpoints.base, 480);
    let old = dial(&cb, endpoints.base + 9);
    let first = packet(480, 1, 3, b"old");
    old.write(&first, None, 1000, None).unwrap();
    let mut buffer = [0u8; 65536];
    let (len, old_host) = endpoints.udp[0].recv_from(&mut buffer).unwrap();
    assert_eq!(&buffer[..len], b"old");
    endpoints.udp[0].send_to(b"old", old_host).unwrap();
    reply(&old, &first);
    let proof = run(host.quiesce(route.clone(), nz(1))).unwrap();
    run(host.activate(route.clone(), proof, key(&route, 2))).unwrap();
    // 同认证peer的旧源先到达，仍不能抢占下一轮映射。
    old.write(&packet(480, 1, 3, b"stale-first"), None, 1000, None).unwrap();
    quiet_udp(&endpoints.udp[0]);
    let next = dial(&cb, endpoints.base + 9);
    assert_ne!(old.local_address, next.local_address);
    let current = packet(480, 2, 3, b"new");
    next.write(&current, None, 1000, None).unwrap();
    let (len, new_host) = endpoints.udp[0].recv_from(&mut buffer).unwrap();
    assert_eq!(&buffer[..len], b"new");
    assert_ne!(new_host, old_host);
    endpoints.udp[0].send_to(b"new", new_host).unwrap();
    reply(&next, &current);
    // 正确epoch也不能在本轮内让第二个源抢占映射。
    old.write(&packet(480, 2, 3, b"steal"), None, 1000, None).unwrap();
    quiet_udp(&endpoints.udp[0]);
    assert!(events.0.lock().unwrap().is_empty());
    run(host.close(route)).unwrap();
    old.close().unwrap();
    next.close().unwrap();
    run(host.shutdown()).unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
}

#[test]
#[ignore = "仅真正云端执行Tailnet18字节预算与旧header拒绝"]
fn tailnet_mtu18_rejects_oversize_and_close_is_final() {
    let (hn, cn, hb, cb) = nodes();
    let (hl, _) = lease("route-epoch-limit-411", &hb.peer_id, None);
    let (cl, _) = lease("route-epoch-limit-411", &cb.peer_id, None);
    let epoch_events = Arc::new(EpochEvents::default());
    let host = GameStreamProxy::new_tailnet_with_stream_control(hb, hl.clone(), requirements(), config(&epoch_events)).unwrap();
    let client = GameStreamProxy::new_tailnet_with_stream_control(cb.clone(), cl.clone(), requirements(), config(&epoch_events)).unwrap();
    let endpoints = Endpoints::bind(41000);
    let (hr, _) = open(&host, &hl, MediaRole::Host, endpoints.base, 490);
    let (cr, events) = open(&client, &cl, MediaRole::Client, endpoints.base, 490);
    let proof = run(host.quiesce(hr.clone(), nz(1))).unwrap();
    run(host.activate(hr.clone(), proof, key(&hr, 2))).unwrap();
    // 固定Tailnet listener保留；旧revision必须在连接本地host之前拒绝。
    let socket = cb.node.dial("tcp", &cb.peer_id, Some(&cb.peer_ip.to_string()), endpoints.base + 21, 3000, None).unwrap();
    let json = serde_json::json!({"schema_version":2,"media_id":490,"generation":1,"stream_revision":1,"channel":"rtsp"}).to_string();
    let mut bytes = (json.len() as u32).to_be_bytes().to_vec();
    bytes.extend(json.as_bytes());
    socket.write(&bytes, None, 1000, None).unwrap();
    let result = socket.read(&mut [0u8; 16], 3000, None);
    assert!(!result.as_ref().is_err_and(|err| matches!(err.code.as_str(), "timeout" | "deadline_exceeded")));
    endpoints.tcp[2].set_nonblocking(true).unwrap();
    assert!(endpoints.tcp[2].accept().is_err());
    let _ = socket.close();
    native().send_to(&vec![0; 1183], ("127.0.0.2", endpoints.base + 9)).unwrap();
    let deadline = Instant::now() + BUDGET;
    loop {
        let errors = events.0.lock().unwrap();
        if let Some(error) = errors.iter().find(|e| e.code == MediaErrorCode::MtuUnsupported) {
            assert!(error.detail.contains("envelope=18"));
            assert!(error.detail.contains("captured_udp=1183"));
            break;
        }
        drop(errors);
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(10));
    }
    assert!(cr.validate().is_err());
    run(client.close(cr)).unwrap();
    let proof = run(host.quiesce(hr.clone(), nz(2))).unwrap();
    run(host.close(hr.clone())).unwrap();
    assert!(run(host.activate(hr.clone(), proof, key(&hr, 3))).is_err());
    released_ports(endpoints.base);
    run(client.shutdown()).unwrap();
    run(host.shutdown()).unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
}
