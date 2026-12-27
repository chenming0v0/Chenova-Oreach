// SPDX-License-Identifier: AGPL-3.0-only
mod support;
mod tailnet_limits;
mod tailnet_socket;
use oreach_media_api::*;
use oreach_media_transport::{GameStreamProxy, TailnetBinding};
use oreach_tunnel::{Config, Node, TunnelEngine};
use std::{
    io::{Read, Write},
    net::{IpAddr, TcpStream, UdpSocket},
    path::PathBuf,
    thread,
    time::{Duration, Instant},
};
use support::*;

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
#[test]
#[ignore = "需要真实云端官方testcontrol与42原生库"]
fn tailnet_six_channels_native_sockets_and_cancel() {
    let (host_node, client_node, hb, cb) = nodes();
    // 显式为本次已登录节点批准媒体测试；授权不来源于diagnostic_echo。
    let (hl, _) = lease("tailnet-explicit-media-57", &hb.peer_id, None);
    let (cl, _) = lease("tailnet-explicit-media-57", &cb.peer_id, None);
    let host = GameStreamProxy::new_tailnet(hb, hl.clone(), requirements()).unwrap();
    let client = GameStreamProxy::new_tailnet(cb, cl.clone(), requirements()).unwrap();
    let endpoints = Endpoints::bind(37000);
    let base = endpoints.base;
    let (op, _) = operation();
    let hr = run(host.open(
        hl.clone(),
        request(
            &hl,
            MediaRole::Host,
            RouteKind::Tailnet,
            "127.0.0.1",
            base,
            80,
        ),
        op,
    ))
    .unwrap();
    let (op, _) = operation();
    let cr = run(client.open(
        cl.clone(),
        request(
            &cl,
            MediaRole::Client,
            RouteKind::Tailnet,
            "127.0.0.2",
            base,
            80,
        ),
        op,
    ))
    .unwrap();
    let lengths = vec![0, 1, 17, 511, 1024, 1190];
    let servers = endpoints.echo(false, lengths.clone());
    let tcp: Vec<_> = ports(base)[..3]
        .iter()
        .map(|&port| {
            thread::spawn(move || {
                let mut s = TcpStream::connect(("127.0.0.2", port)).unwrap();
                s.set_read_timeout(Some(BUDGET)).unwrap();
                s.set_write_timeout(Some(BUDGET)).unwrap();
                let bytes: Vec<u8> = (0..4096).map(|n| (n % 256) as u8).collect();
                s.write_all(&bytes).unwrap();
                let mut result = vec![0; bytes.len()];
                s.read_exact(&mut result).unwrap();
                assert_eq!(result, bytes);
                s
            })
        })
        .collect();
    let udp: Vec<_> = ports(base)[3..]
        .iter()
        .map(|&port| {
            let lengths = lengths.clone();
            thread::spawn(move || {
                let s = UdpSocket::bind("127.0.0.1:0").unwrap();
                s.set_read_timeout(Some(BUDGET)).unwrap();
                for len in lengths {
                    let bytes: Vec<u8> = (0..len).map(|n| (n % 256) as u8).collect();
                    s.send_to(&bytes, ("127.0.0.2", port)).unwrap();
                    let mut result = [0; 65536];
                    let (n, from) = s.recv_from(&mut result).unwrap();
                    assert_eq!(from.port(), port);
                    assert_eq!(&result[..n], bytes);
                }
            })
        })
        .collect();
    let sockets: Vec<_> = tcp.into_iter().map(|job| job.join().unwrap()).collect();
    for job in udp {
        job.join().unwrap();
    }
    let started = Instant::now();
    run(client.close(cr)).unwrap();
    run(host.close(hr)).unwrap();
    assert!(started.elapsed() < Duration::from_secs(2));
    drop(sockets);
    for job in servers {
        job.join().unwrap();
    }
    run(client.shutdown()).unwrap();
    run(host.shutdown()).unwrap();
    client_node.stop(10000).unwrap();
    host_node.stop(10000).unwrap();
}

#[test]
#[ignore = "仅真正云端执行完整FIN合同，入口强制包含此测试"]
fn tailnet_fin_contract_gate() {
    let (hn, cn, hb, cb) = nodes();
    let (hl, _) = lease("tailnet-fin-57", &hb.peer_id, None);
    let (cl, _) = lease("tailnet-fin-57", &cb.peer_id, None);
    let host = GameStreamProxy::new_tailnet(hb, hl.clone(), requirements()).unwrap();
    let client = GameStreamProxy::new_tailnet(cb, cl.clone(), requirements()).unwrap();
    let endpoints = Endpoints::bind(39000);
    let base = endpoints.base;
    let (op, _) = operation();
    let hr = run(host.open(
        hl.clone(),
        request(
            &hl,
            MediaRole::Host,
            RouteKind::Tailnet,
            "127.0.0.1",
            base,
            90,
        ),
        op,
    ))
    .unwrap();
    let (op, _) = operation();
    let cr = run(client.open(
        cl.clone(),
        request(
            &cl,
            MediaRole::Client,
            RouteKind::Tailnet,
            "127.0.0.2",
            base,
            90,
        ),
        op,
    ))
    .unwrap();
    let servers = endpoints.echo(true, vec![7]);
    let clients = six_clients(base, true, vec![7]);
    let mut succeeded = true;
    for job in clients {
        succeeded &= job.join().is_ok();
    }
    run(client.close(cr)).unwrap();
    run(host.close(hr)).unwrap();
    for job in servers {
        succeeded &= job.join().is_ok();
    }
    run(client.shutdown()).unwrap();
    run(host.shutdown()).unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
    assert!(
        succeeded,
        "真实tsnet TCP FIN反向响应未通过；不得标记完整六通道合同通过"
    );
}
