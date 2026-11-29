// SPDX-License-Identifier: AGPL-3.0-only
use super::support::*;
use oreach_media_transport::GameStreamProxy;
use ornova::{
    CancelHandle, DirectListener, DirectSession, Grant, Identity, Invitation, MediaSession,
};
use std::{
    net::UdpSocket,
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Arc,
    },
    thread,
    time::{Duration, Instant},
};

// 沿用Ornova的真实限长UDP路径：只转发密文，不替代QUIC或伪造PMTU结果。
pub struct DatagramPath {
    stop: Arc<AtomicBool>,
    pub dropped: Arc<[AtomicUsize; 2]>,
    worker: Option<thread::JoinHandle<()>>,
}
impl Drop for DatagramPath {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        self.worker.take().unwrap().join().unwrap();
    }
}
fn wait_size(session: &MediaSession, expected: usize) {
    let deadline = Instant::now() + BUDGET;
    loop {
        let size = session.max_datagram_size().unwrap();
        assert!(size <= expected);
        if size == expected {
            return;
        }
        assert!(
            Instant::now() < deadline,
            "PMTU未到达{expected}，实际{size}"
        );
        thread::sleep(Duration::from_millis(20));
    }
}
pub fn asymmetric_pair() -> (Pair, DatagramPath) {
    cloud();
    let client_identity = Identity::generate().unwrap();
    let mut listener = DirectListener::bind_with_grant(
        Identity::generate().unwrap(),
        "127.0.0.1:0".parse().unwrap(),
        None,
        Some(client_identity.public_key()),
        Grant::MediaSession,
    )
    .unwrap();
    let host_address = listener.local_addr().unwrap();
    let proxy = UdpSocket::bind("127.0.0.1:0").unwrap();
    proxy
        .set_read_timeout(Some(Duration::from_millis(10)))
        .unwrap();
    let mut doc: serde_json::Value = serde_json::from_str(
        &Invitation::from_uri(&listener.invite().unwrap())
            .unwrap()
            .to_json()
            .unwrap(),
    )
    .unwrap();
    doc["candidates"][0]["port"] = proxy.local_addr().unwrap().port().into();
    let invite = Invitation::from_json(&doc.to_string())
        .unwrap()
        .to_uri()
        .unwrap();
    let stop = Arc::new(AtomicBool::new(false));
    let dropped = Arc::new([AtomicUsize::new(0), AtomicUsize::new(0)]);
    let stopping = stop.clone();
    let drops = dropped.clone();
    let worker = thread::spawn(move || {
        let mut client = None;
        let mut buffer = [0; 65536];
        while !stopping.load(Ordering::Acquire) {
            let (len, source) = match proxy.recv_from(&mut buffer) {
                Ok(packet) => packet,
                Err(e)
                    if matches!(
                        e.kind(),
                        std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock
                    ) =>
                {
                    continue
                }
                Err(e) => panic!("{e}"),
            };
            let direction = usize::from(source == host_address);
            if direction == 0 {
                client = Some(source);
            }
            if len > [1452, 1200][direction] {
                drops[direction].fetch_add(1, Ordering::Relaxed);
                continue;
            }
            let destination = if direction == 0 {
                host_address
            } else {
                client.unwrap()
            };
            proxy.send_to(&buffer[..len], destination).unwrap();
        }
    });
    let path = DatagramPath {
        stop,
        dropped,
        worker: Some(worker),
    };
    let pending = thread::spawn(move || {
        DirectSession::connect_with_grant_cancellable(
            client_identity,
            &invite,
            BUDGET,
            None,
            CancelHandle::new(),
            Grant::MediaSession,
        )
        .unwrap()
    });
    let host = listener.accept(BUDGET).unwrap();
    let client = pending.join().unwrap();
    let id = host.session_id();
    assert_eq!(id, client.session_id());
    let hp = host.peer_device_id();
    let cp = client.peer_device_id();
    let host_session = host.into_media().unwrap();
    let client_session = client.into_media().unwrap();
    // 固定Quinn的QUIC/DATAGRAM开销38字节；两方向容量由真实探测取得。
    wait_size(&client_session, 1414);
    wait_size(&host_session, 1162);
    let (host_lease, host_guard) = lease(&id, &hp, Some(host_session.clone()));
    let (client_lease, client_guard) = lease(&id, &cp, Some(client_session.clone()));
    let pair = Pair {
        host: GameStreamProxy::new_quic(host_session.clone(), host_lease.clone(), requirements())
            .unwrap(),
        client: GameStreamProxy::new_quic(
            client_session.clone(),
            client_lease.clone(),
            requirements(),
        )
        .unwrap(),
        host_lease,
        client_lease,
        host_guard,
        client_guard,
        host_session,
        client_session,
    };
    (pair, path)
}
