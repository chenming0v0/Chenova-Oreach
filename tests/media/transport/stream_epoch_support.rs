// SPDX-License-Identifier: AGPL-3.0-only
use super::support::*;
use oreach_media_api::*;
use oreach_media_transport::{GameStreamProxy, RouteEpochEvents, RouteStreamConfig};
use std::{
    io::{Read, Write},
    net::{SocketAddr, TcpListener, TcpStream, UdpSocket},
    sync::{Arc, Mutex},
    thread,
    time::{Duration, Instant},
};

#[derive(Default)]
pub struct EpochEvents(pub Mutex<Vec<(StreamKey, MediaChannel, MediaError)>>);
impl RouteEpochEvents for EpochEvents {
    fn connection_closed(&self, key: &StreamKey, channel: MediaChannel, error: MediaError) {
        self.0.lock().unwrap().push((key.clone(), channel, error));
    }
}
pub fn config(events: &Arc<EpochEvents>) -> RouteStreamConfig {
    RouteStreamConfig::negotiated(StreamControlProfile::StreamV2, events.clone())
}
pub fn pair() -> (Pair, Arc<EpochEvents>) {
    let (host_session, client_session, id, hp, cp) = quic_pair();
    let (host_lease, host_guard) = lease(&id, &hp, Some(host_session.clone()));
    let (client_lease, client_guard) = lease(&id, &cp, Some(client_session.clone()));
    let events = Arc::new(EpochEvents::default());
    let host = GameStreamProxy::new_quic_with_stream_control(
        host_session.clone(), host_lease.clone(), requirements(), config(&events),
    ).unwrap();
    let client = GameStreamProxy::new_quic_with_stream_control(
        client_session.clone(), client_lease.clone(), requirements(), config(&events),
    ).unwrap();
    (Pair { host, client, host_lease, client_lease, host_guard, client_guard, host_session, client_session }, events)
}
pub fn key(route: &RouteLease, revision: u64) -> StreamKey {
    StreamKey {
        context: route.descriptor().context.clone(),
        request_id: Some(StreamRequestId::new(format!("{revision:032x}")).unwrap()),
        revision: nz(revision),
    }
}
pub fn packet(wire: u64, revision: u64, channel: u8, bytes: &[u8]) -> Vec<u8> {
    let mut packet = vec![2, channel];
    packet.extend(wire.to_be_bytes());
    packet.extend(revision.to_be_bytes());
    packet.extend(bytes);
    packet
}
pub fn native() -> UdpSocket {
    let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
    socket.set_read_timeout(Some(BUDGET)).unwrap();
    socket
}
pub fn exchange(source: &UdpSocket, endpoint: &UdpSocket, port: u16, payload: &[u8]) -> SocketAddr {
    source.send_to(payload, ("127.0.0.2", port)).unwrap();
    endpoint.set_read_timeout(Some(BUDGET)).unwrap();
    let mut buffer = [0u8; 65536];
    let (len, host_source) = endpoint.recv_from(&mut buffer).unwrap();
    assert_eq!(&buffer[..len], payload);
    endpoint.send_to(payload, host_source).unwrap();
    let (len, from) = source.recv_from(&mut buffer).unwrap();
    assert_eq!(&buffer[..len], payload);
    assert_eq!(from, SocketAddr::from(([127, 0, 0, 2], port)));
    host_source
}
pub fn quiet_udp(socket: &UdpSocket) {
    socket.set_read_timeout(Some(Duration::from_millis(180))).unwrap();
    let err = socket.recv_from(&mut [0u8; 65536]).unwrap_err();
    assert!(matches!(err.kind(), std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock));
    socket.set_read_timeout(Some(BUDGET)).unwrap();
}
pub fn accept(listener: &TcpListener) -> TcpStream {
    listener.set_nonblocking(true).unwrap();
    let deadline = Instant::now() + BUDGET;
    loop {
        match listener.accept() {
            Ok((socket, _)) => {
                socket.set_read_timeout(Some(BUDGET)).unwrap();
                socket.set_write_timeout(Some(BUDGET)).unwrap();
                return socket;
            }
            Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                assert!(Instant::now() < deadline, "未收到转发TCP连接");
                thread::sleep(Duration::from_millis(10));
            }
            Err(err) => panic!("{err}"),
        }
    }
}
pub fn connected_tcp(endpoints: &Endpoints, channel: usize) -> (TcpStream, TcpStream) {
    let mut client = TcpStream::connect(("127.0.0.2", ports(endpoints.base)[channel])).unwrap();
    client.set_read_timeout(Some(BUDGET)).unwrap();
    client.set_write_timeout(Some(BUDGET)).unwrap();
    client.write_all(b"epoch").unwrap();
    let mut host = accept(&endpoints.tcp[channel]);
    let mut data = [0; 5];
    host.read_exact(&mut data).unwrap();
    assert_eq!(&data, b"epoch");
    host.write_all(&data).unwrap();
    client.read_exact(&mut data).unwrap();
    assert_eq!(&data, b"epoch");
    (client, host)
}
pub fn retire_native_tcp(client: &mut TcpStream, host: &mut TcpStream) {
    // native先FIN，路由保留反向连接至quiesce；固定端口不会成为主动关闭方的TIME_WAIT。
    client.shutdown(std::net::Shutdown::Write).unwrap();
    assert_eq!(host.read(&mut [0u8; 1]).unwrap(), 0);
}
pub fn closed_tcp(mut socket: TcpStream) {
    socket.set_read_timeout(Some(Duration::from_secs(1))).unwrap();
    match socket.read(&mut [0u8; 16]) {
        Ok(0) => {}
        Err(err) if matches!(err.kind(), std::io::ErrorKind::ConnectionReset | std::io::ErrorKind::ConnectionAborted | std::io::ErrorKind::BrokenPipe) => {}
        other => panic!("quiesce后旧TCP必须已关闭: {other:?}"),
    }
}
pub fn fixed_ports(base: u16) {
    for port in &ports(base)[..3] { assert!(TcpListener::bind(("127.0.0.2", *port)).is_err()); }
    for port in &ports(base)[3..] { assert!(UdpSocket::bind(("127.0.0.2", *port)).is_err()); }
}
pub fn released_ports(base: u16) {
    for port in &ports(base)[..3] { TcpListener::bind(("127.0.0.2", *port)).unwrap(); }
    for port in &ports(base)[3..] { UdpSocket::bind(("127.0.0.2", *port)).unwrap(); }
}
