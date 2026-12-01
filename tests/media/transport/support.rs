// SPDX-License-Identifier: AGPL-3.0-only
#![allow(dead_code)]
use oreach_media_api::*;
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use ornova::{CancelHandle, DirectListener, DirectSession, Grant, Identity, MediaSession};
use std::{
    future::Future,
    io::{Read, Write},
    net::{SocketAddr, TcpListener, UdpSocket},
    num::NonZeroU64,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
    task::{Context, Poll, Wake, Waker},
    thread,
    time::Duration,
};

pub const BUDGET: Duration = Duration::from_secs(10);
pub fn cloud() {
    assert_eq!(
        std::env::var("GITHUB_ACTIONS").as_deref(),
        Ok("true"),
        "仅GitHub云端执行"
    );
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
    assert_eq!(
        std::env::var("OREACH_MEDIA_CLOUD_ACK").as_deref(),
        Ok("hosted-runner")
    );
}
pub fn nz(value: u64) -> NonZeroU64 {
    NonZeroU64::new(value).unwrap()
}
pub struct ThreadWake(thread::Thread);
impl Wake for ThreadWake {
    fn wake(self: Arc<Self>) {
        self.0.unpark();
    }
}
pub fn run<T>(future: impl Future<Output = T>) -> T {
    let waker = Waker::from(Arc::new(ThreadWake(thread::current())));
    let mut context = Context::from_waker(&waker);
    let mut future = Box::pin(future);
    loop {
        match future.as_mut().poll(&mut context) {
            Poll::Ready(value) => return value,
            Poll::Pending => thread::park_timeout(Duration::from_secs(1)),
        }
    }
}
pub struct Guard {
    pub descriptor: LeaseDescriptor,
    pub alive: AtomicBool,
    pub session: Option<MediaSession>,
}
impl Cancellation for Guard {
    fn cancel(&self) {
        self.alive.store(false, Ordering::Release);
    }
    fn is_cancelled(&self) -> bool {
        !self.alive.load(Ordering::Acquire)
    }
}
impl LeaseGuard for Guard {
    fn validate(&self, descriptor: &LeaseDescriptor) -> MediaResult<()> {
        if descriptor != &self.descriptor
            || self.is_cancelled()
            || self.session.as_ref().is_some_and(|s| s.is_closed())
        {
            return Err(MediaError {
                code: MediaErrorCode::Unauthorized,
                stage: MediaStage::Authorization,
                detail: "云端实际认证会话租约已撤销".into(),
                retryable: false,
                upstream_code: None,
            });
        }
        Ok(())
    }
}
pub fn lease(
    id: &str,
    peer: &str,
    session: Option<MediaSession>,
) -> (Arc<SessionLease>, Arc<Guard>) {
    let descriptor = LeaseDescriptor {
        id: id.into(),
        peer_device_id: peer.into(),
        generation: Generation(nz(1)),
    };
    let guard = Arc::new(Guard {
        descriptor: descriptor.clone(),
        alive: AtomicBool::new(true),
        session,
    });
    (
        Arc::new(SessionLease::from_authenticated(descriptor, guard.clone()).unwrap()),
        guard,
    )
}
#[derive(Default)]
pub struct Events(pub Mutex<Vec<MediaError>>);
impl BackendEvents for Events {
    fn emit(&self, _: &MediaContext, event: BackendEvent) {
        if let BackendEvent::Error(err) = event {
            self.0.lock().unwrap().push(err);
        }
    }
}
#[derive(Default)]
pub struct Cancel(AtomicBool);
impl Cancellation for Cancel {
    fn cancel(&self) {
        self.0.store(true, Ordering::Release);
    }
    fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
}
pub fn operation() -> (OperationContext, Arc<Events>) {
    let events = Arc::new(Events::default());
    (
        OperationContext {
            operation_id: OperationId(nz(1)),
            cancellation: Arc::new(Cancel::default()),
            events: events.clone(),
        },
        events,
    )
}
pub fn requirements() -> DatagramRequirements {
    DatagramRequirements {
        video_overhead: 64,
        max_audio_payload: 512,
        max_control_payload: 1024,
        requested_video_packet_size: 1024,
    }
}
pub fn request(
    lease: &SessionLease,
    role: MediaRole,
    kind: RouteKind,
    ip: &str,
    base: u16,
    wire: u64,
) -> RouteOpenRequest {
    let examples: serde_json::Value = serde_json::from_str(include_str!(
        "../../../engine/media-api/schema/examples.json"
    ))
    .unwrap();
    let mut request: RouteOpenRequest = serde_json::from_value(
        examples
            .as_array()
            .unwrap()
            .iter()
            .find(|x| x["name"] == "route-open")
            .unwrap()["value"]
            .clone(),
    )
    .unwrap();
    request.context = MediaContext {
        media_id: MediaSessionId(nz(wire + if role == MediaRole::Host { 100 } else { 200 })),
        wire_media_id: WireMediaId(nz(wire)),
        session_id: lease.descriptor().id.clone(),
        generation: lease.descriptor().generation,
    };
    request.offer.media_id = request.context.wire_media_id;
    request.offer.session_id = request.context.session_id.clone();
    request.offer.generation = request.context.generation;
    request.offer.base_port = base;
    request.local_endpoint = LocalGameStreamEndpoint::from_base(ip.parse().unwrap(), base).unwrap();
    request.role = role;
    request.kind = kind;
    request
}
pub fn quic_pair() -> (MediaSession, MediaSession, String, String, String) {
    cloud();
    let host_identity = Identity::generate().unwrap();
    let client_identity = Identity::generate().unwrap();
    let mut listener = DirectListener::bind_with_grant(
        host_identity,
        "127.0.0.1:0".parse().unwrap(),
        None,
        Some(client_identity.public_key()),
        Grant::MediaSession,
    )
    .unwrap();
    let invite = listener.invite().unwrap();
    let client = thread::spawn(move || {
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
    let client = client.join().unwrap();
    assert_eq!(host.grant(), Grant::MediaSession);
    assert_eq!(client.grant(), Grant::MediaSession);
    let id = host.session_id();
    assert_eq!(id, client.session_id());
    let host_peer = host.peer_device_id();
    let client_peer = client.peer_device_id();
    (
        host.into_media().unwrap(),
        client.into_media().unwrap(),
        id,
        host_peer,
        client_peer,
    )
}
pub struct Pair {
    pub host: GameStreamProxy,
    pub client: GameStreamProxy,
    pub host_lease: Arc<SessionLease>,
    pub client_lease: Arc<SessionLease>,
    pub host_guard: Arc<Guard>,
    pub client_guard: Arc<Guard>,
    pub host_session: MediaSession,
    pub client_session: MediaSession,
}
impl Pair {
    pub fn new() -> Self {
        let (host_session, client_session, id, host_peer, client_peer) = quic_pair();
        let (host_lease, host_guard) = lease(&id, &host_peer, Some(host_session.clone()));
        let (client_lease, client_guard) = lease(&id, &client_peer, Some(client_session.clone()));
        Self {
            host: GameStreamProxy::new_quic(
                host_session.clone(),
                host_lease.clone(),
                requirements(),
            )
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
        }
    }
    pub fn open(&self, base: u16, wire: u64) -> (Arc<RouteLease>, Arc<RouteLease>, Arc<Events>) {
        let (op, events) = operation();
        let host = run(self.host.open(
            self.host_lease.clone(),
            request(
                &self.host_lease,
                MediaRole::Host,
                RouteKind::Quic,
                "127.0.0.1",
                base,
                wire,
            ),
            op,
        ))
        .unwrap();
        let (mut op, _) = operation();
        // 两端错误汇入同一记录，保留路由取消前真正的首个错误。
        op.events = events.clone();
        let client = run(self.client.open(
            self.client_lease.clone(),
            request(
                &self.client_lease,
                MediaRole::Client,
                RouteKind::Quic,
                "127.0.0.2",
                base,
                wire,
            ),
            op,
        ))
        .unwrap();
        (host, client, events)
    }
}
impl Drop for Pair {
    fn drop(&mut self) {
        run(self.client.shutdown()).unwrap();
        run(self.host.shutdown()).unwrap();
        self.client_session.close().unwrap();
        self.host_session.close().unwrap();
    }
}
pub fn ports(base: u16) -> [u16; 6] {
    [base, base - 5, base + 21, base + 9, base + 10, base + 11]
}
pub struct Endpoints {
    pub base: u16,
    pub tcp: Vec<TcpListener>,
    pub udp: Vec<UdpSocket>,
}
impl Endpoints {
    pub fn bind(start: u16) -> Self {
        for base in (start..start + 1000).step_by(32) {
            let p = ports(base);
            let tcp: std::io::Result<Vec<_>> = p[..3]
                .iter()
                .map(|&p| TcpListener::bind(("127.0.0.1", p)))
                .collect();
            let Ok(tcp) = tcp else { continue };
            let udp: std::io::Result<Vec<_>> = p[3..]
                .iter()
                .map(|&p| UdpSocket::bind(("127.0.0.1", p)))
                .collect();
            let Ok(udp) = udp else { continue };
            for s in &udp {
                s.set_read_timeout(Some(BUDGET)).unwrap();
            }
            return Self { base, tcp, udp };
        }
        panic!("无法保留测试端口组")
    }
    pub fn echo(self, tcp_fin: bool, lengths: Vec<usize>) -> Vec<thread::JoinHandle<()>> {
        let mut workers = Vec::new();
        for listener in self.tcp {
            workers.push(thread::spawn(move || {
                listener.set_nonblocking(true).unwrap();
                let deadline = std::time::Instant::now() + BUDGET;
                let mut stream = loop {
                    match listener.accept() {
                        Ok((s, _)) => break s,
                        Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                            assert!(std::time::Instant::now() < deadline);
                            thread::sleep(Duration::from_millis(10));
                        }
                        Err(e) => panic!("{e}"),
                    }
                };
                stream.set_read_timeout(Some(BUDGET)).unwrap();
                stream.set_write_timeout(Some(BUDGET)).unwrap();
                let mut data = Vec::new();
                if tcp_fin {
                    stream.read_to_end(&mut data).unwrap();
                } else {
                    data.resize(4096, 0);
                    stream.read_exact(&mut data).unwrap();
                }
                stream.write_all(&data).unwrap();
                if tcp_fin {
                    stream.shutdown(std::net::Shutdown::Write).unwrap();
                } else {
                    let mut eof = [0];
                    let _ = stream.read(&mut eof);
                }
            }));
        }
        for socket in self.udp {
            let lengths = lengths.clone();
            workers.push(thread::spawn(move || {
                let mut buffer = [0; 65536];
                let mut source: Option<SocketAddr> = None;
                for len in lengths {
                    let (n, from) = socket.recv_from(&mut buffer).unwrap();
                    assert_eq!(n, len);
                    assert_ne!(from.port(), socket.local_addr().unwrap().port());
                    if let Some(old) = source {
                        assert_eq!(old, from);
                    }
                    source = Some(from);
                    socket.send_to(&buffer[..n], from).unwrap();
                }
            }));
        }
        workers
    }
}
pub fn tcp_clients(base: u16, tcp_fin: bool) -> Vec<thread::JoinHandle<()>> {
    let p = ports(base);
    let mut workers = Vec::new();
    for &port in &p[..3] {
        workers.push(thread::spawn(move || {
            let mut stream = std::net::TcpStream::connect(("127.0.0.2", port)).unwrap();
            stream.set_read_timeout(Some(BUDGET)).unwrap();
            stream.set_write_timeout(Some(BUDGET)).unwrap();
            let bytes: Vec<u8> = (0..4096).map(|n| (n % 256) as u8).collect();
            stream.write_all(&bytes).unwrap();
            if tcp_fin {
                stream.shutdown(std::net::Shutdown::Write).unwrap();
            }
            if tcp_fin {
                let mut response = Vec::new();
                stream.read_to_end(&mut response).unwrap();
                assert_eq!(
                    response.len(),
                    bytes.len(),
                    "TCP半关闭响应提前EOF: received={} expected={}",
                    response.len(),
                    bytes.len()
                );
                assert_eq!(response, bytes);
            } else {
                let mut response = vec![0; bytes.len()];
                stream.read_exact(&mut response).unwrap();
                assert_eq!(response, bytes);
                thread::sleep(Duration::from_millis(100));
            }
        }));
    }
    workers
}
pub fn six_clients(base: u16, tcp_fin: bool, lengths: Vec<usize>) -> Vec<thread::JoinHandle<()>> {
    let p = ports(base);
    let mut workers = tcp_clients(base, tcp_fin);
    for &port in &p[3..] {
        let lengths = lengths.clone();
        workers.push(thread::spawn(move || {
            let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
            socket.set_read_timeout(Some(BUDGET)).unwrap();
            let mut buffer = [0; 65536];
            for len in lengths {
                let bytes: Vec<u8> = (0..len).map(|n| (n % 256) as u8).collect();
                socket.send_to(&bytes, ("127.0.0.2", port)).unwrap();
                let (n, from) = socket.recv_from(&mut buffer).unwrap();
                assert_eq!(from, SocketAddr::new("127.0.0.2".parse().unwrap(), port));
                assert_eq!(&buffer[..n], bytes);
            }
        }));
    }
    workers
}
