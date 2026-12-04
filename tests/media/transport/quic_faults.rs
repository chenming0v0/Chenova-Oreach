// SPDX-License-Identifier: AGPL-3.0-only
use super::{quic_path::asymmetric_pair, support::*};
use oreach_media_api::*;
use std::{
    io::{Read, Write},
    net::{Shutdown, TcpListener, TcpStream, UdpSocket},
    sync::{atomic::Ordering, mpsc},
    thread,
    time::{Duration, Instant},
};

fn accept(listener: TcpListener) -> TcpStream {
    listener.set_nonblocking(true).unwrap();
    let deadline = Instant::now() + BUDGET;
    let stream = loop {
        match listener.accept() {
            Ok((stream, _)) => break stream,
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                assert!(Instant::now() < deadline, "TCP代理未连接端点");
                thread::sleep(Duration::from_millis(10));
            }
            Err(e) => panic!("{e}"),
        }
    };
    stream.set_read_timeout(Some(BUDGET)).unwrap();
    stream.set_write_timeout(Some(BUDGET)).unwrap();
    stream
}
fn payload(len: usize) -> Vec<u8> {
    (0..len).map(|n| (n % 256) as u8).collect()
}
struct PendingFin {
    release: Vec<mpsc::SyncSender<()>>,
    workers: Vec<thread::JoinHandle<()>>,
}
impl PendingFin {
    fn start(base: u16, listeners: Vec<TcpListener>) -> Self {
        let mut pending = Self {
            release: Vec::new(),
            workers: Vec::new(),
        };
        let (seen, requests) = mpsc::channel();
        for (listener, port) in listeners.into_iter().zip(ports(base)) {
            let (release, ready) = mpsc::sync_channel(1);
            pending.release.push(release);
            let seen = seen.clone();
            pending.workers.push(thread::spawn(move || {
                let mut stream = accept(listener);
                let mut request = Vec::new();
                stream.read_to_end(&mut request).unwrap();
                assert_eq!(request, payload(32768));
                seen.send(()).unwrap();
                // 主线程确认三路FIN后才放行响应，反向数据超过QUIC单块及事件队列容量。
                ready.recv_timeout(BUDGET).unwrap();
                stream.write_all(&payload(131072)).unwrap();
                stream.shutdown(Shutdown::Write).unwrap();
            }));
            pending.workers.push(thread::spawn(move || {
                let mut stream = TcpStream::connect(("127.0.0.2", port)).unwrap();
                stream.set_read_timeout(Some(BUDGET)).unwrap();
                stream.set_write_timeout(Some(BUDGET)).unwrap();
                stream.write_all(&payload(32768)).unwrap();
                stream.shutdown(Shutdown::Write).unwrap();
                let mut response = Vec::new();
                stream.read_to_end(&mut response).unwrap();
                assert_eq!(response, payload(131072));
            }));
        }
        drop(seen);
        for _ in 0..3 {
            requests.recv_timeout(BUDGET).unwrap();
        }
        pending
    }
    fn finish(self, events: &Events) {
        for release in self.release {
            release.send(()).unwrap();
        }
        let mut completed = true;
        for worker in self.workers {
            completed &= worker.join().is_ok();
        }
        assert!(completed, "TCP FIN复制失败: {:?}", events.0.lock().unwrap());
        assert!(events.0.lock().unwrap().is_empty());
    }
}

#[test]
#[ignore = "仅云端真实QUIC非对称PMTU和三TCP半关闭"]
fn asymmetric_receive_keeps_half_closed_tcp_and_routes_alive() {
    cloud();
    let (pair, path) = asymmetric_pair();
    let Endpoints { base, tcp, udp } = Endpoints::bind(47000);
    let (host, client, events) = pair.open(base, 88);
    let pending = PendingFin::start(base, tcp);
    let send_max = pair.client.mtu_plan().max_udp_payload;
    let reply_max = pair.host.mtu_plan().max_udp_payload;
    assert_eq!((send_max, reply_max), (1404, 1152));
    for (endpoint, port) in udp.iter().zip(&ports(base)[3..]) {
        let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
        socket.set_read_timeout(Some(BUDGET)).unwrap();
        let mut buffer = [0; 65536];
        for len in [0, 1, 1320, 1400, send_max] {
            let request = payload(len);
            socket.send_to(&request, ("127.0.0.2", *port)).unwrap();
            let (n, source) = endpoint.recv_from(&mut buffer).unwrap();
            assert_eq!(&buffer[..n], request);
            // 反向只能按自己的发送容量回包，不能把大包原样反射到较小路径。
            let response = payload(len.min(reply_max));
            endpoint.send_to(&response, source).unwrap();
            let (n, from) = socket.recv_from(&mut buffer).unwrap();
            assert_eq!(from, std::net::SocketAddr::from(([127, 0, 0, 2], *port)));
            assert_eq!(&buffer[..n], response);
        }
    }
    host.validate().unwrap();
    client.validate().unwrap();
    assert_eq!(pair.host.statistics(&host).unwrap().oversize, [0; 3]);
    pending.finish(&events);
    assert!(!pair.host_session.is_closed());
    assert!(!pair.client_session.is_closed());
    println!("fault88 asymmetric_send_payloads={send_max}/{reply_max} reverse_probe_drops={} tcp_fin_response_bytes=131072", path.dropped[1].load(Ordering::Relaxed));
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
    // 会话关停时路径仍存活，避免把清理变成故障注入。
    drop(pair);
    drop(path);
}

#[test]
#[ignore = "仅云端真实QUIC服务端先FIN，客户端继续上传"]
fn server_fin_preserves_client_upload_on_all_tcp_channels() {
    cloud();
    let pair = Pair::new();
    let Endpoints {
        base,
        tcp,
        udp: _udp,
    } = Endpoints::bind(49000);
    let (host, client, events) = pair.open(base, 89);
    let mut workers = Vec::new();
    for (listener, port) in tcp.into_iter().zip(ports(base)) {
        workers.push(thread::spawn(move || {
            let mut stream = accept(listener);
            stream.write_all(b"ready\0").unwrap();
            stream.shutdown(Shutdown::Write).unwrap();
            let mut request = Vec::new();
            stream.read_to_end(&mut request).unwrap();
            assert_eq!(request, payload(131072));
        }));
        workers.push(thread::spawn(move || {
            let mut stream = TcpStream::connect(("127.0.0.2", port)).unwrap();
            stream.set_read_timeout(Some(BUDGET)).unwrap();
            stream.set_write_timeout(Some(BUDGET)).unwrap();
            let mut response = Vec::new();
            stream.read_to_end(&mut response).unwrap();
            assert_eq!(response, b"ready\0");
            stream.write_all(&payload(131072)).unwrap();
            stream.shutdown(Shutdown::Write).unwrap();
        }));
    }
    let mut completed = true;
    for worker in workers {
        completed &= worker.join().is_ok();
    }
    assert!(completed, "反向FIN复制失败: {:?}", events.0.lock().unwrap());
    assert!(events.0.lock().unwrap().is_empty());
    host.validate().unwrap();
    client.validate().unwrap();
    run(pair.client.close(client)).unwrap();
    run(pair.host.close(host)).unwrap();
}
