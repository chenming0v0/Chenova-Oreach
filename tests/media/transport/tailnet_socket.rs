// SPDX-License-Identifier: AGPL-3.0-only
use super::{nodes, support::*};
use oreach_tunnel::Socket;
use std::{net::SocketAddr, thread, time::Duration};

fn read_until_fin(socket: &Socket) -> Vec<u8> {
    let mut result = Vec::new();
    loop {
        let mut buffer = [0; 4096];
        let n = socket.read(&mut buffer, 5000, None).unwrap().count;
        if n == 0 {
            return result;
        }
        result.extend_from_slice(&buffer[..n]);
    }
}
fn write(socket: &Socket, bytes: &[u8]) {
    let mut offset = 0;
    while offset < bytes.len() {
        let n = socket.write(&bytes[offset..], None, 5000, None).unwrap();
        assert!(n > 0);
        offset += n;
    }
}

#[test]
#[ignore = "仅云端真实动态库与官方双节点"]
fn tailnet_socket_fin_idempotence_cancel_udp_and_bind() {
    let (hn, cn, hb, cb) = nodes();
    let ip = hb.local_ip.to_string();
    let listener = hn.listen_tcp(Some(&ip), 0, 3000).unwrap();
    let port = listener.local_address.parse::<SocketAddr>().unwrap().port();
    assert_eq!(
        hn.listen_tcp(Some(&ip), port, 3000).err().unwrap().code,
        "address_in_use"
    );
    let client = cn
        .dial("tcp", &cb.peer_id, Some(&ip), port, 5000, None)
        .unwrap();
    let server = listener.accept(5000, None).unwrap();
    let cancel = cb.runtime.cancellation().unwrap();
    cancel.cancel().unwrap();
    assert_eq!(
        client.shutdown_write(1000, Some(&cancel)).unwrap_err().code,
        "canceled"
    );
    let expected = b"request\0FIN\xff";
    let reply = b"response\0after-EOF\xff";
    let job = thread::spawn(move || {
        assert_eq!(read_until_fin(&server), expected);
        write(&server, reply);
        server.shutdown_write(3000, None).unwrap();
        server.shutdown_write(3000, None).unwrap();
    });
    write(&client, expected);
    client.shutdown_write(3000, None).unwrap();
    client.clone().shutdown_write(3000, None).unwrap();
    assert_eq!(
        client.write(b"late", None, 1000, None).unwrap_err().code,
        "write_closed"
    );
    assert_eq!(read_until_fin(&client), reply);
    job.join().unwrap();
    client.close().unwrap();
    assert_eq!(
        client.shutdown_write(1000, None).unwrap_err().code,
        "invalid_handle"
    );
    listener.close().unwrap();
    hn.listen_tcp(Some(&ip), port, 3000)
        .unwrap()
        .close()
        .unwrap();

    let udp = hn.listen_udp(Some(&ip), 0, 3000).unwrap();
    let port = udp.local_address.parse::<SocketAddr>().unwrap().port();
    assert_eq!(
        hn.listen_udp(Some(&ip), port, 3000).err().unwrap().code,
        "address_in_use"
    );
    let connected = cn
        .dial("udp", &cb.peer_id, Some(&ip), port, 5000, None)
        .unwrap();
    for socket in [&udp, &connected] {
        assert_eq!(
            socket.shutdown_write(1000, None).unwrap_err().code,
            "unsupported"
        );
    }
    // 拒绝UDP半关闭后仍能发送真实零长度数据报。
    assert_eq!(connected.write(&[], None, 3000, None).unwrap(), 0);
    let read = udp.read(&mut [0; 8], 5000, None).unwrap();
    assert_eq!(read.count, 0);
    udp.write(&[], Some(&read.from), 3000, None).unwrap();
    assert_eq!(connected.read(&mut [0; 8], 5000, None).unwrap().count, 0);
    udp.close().unwrap();
    hn.listen_udp(Some(&ip), port, 3000)
        .unwrap()
        .close()
        .unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
    assert_eq!(
        connected.shutdown_write(1000, None).unwrap_err().code,
        "invalid_handle"
    );
}

#[test]
#[ignore = "仅云端真实Tailnet端口回滚与租约撤销"]
fn tailnet_conflict_rolls_back_and_revocation_releases_ports() {
    use oreach_media_api::*;
    use oreach_media_transport::GameStreamProxy;
    let (hn, cn, hb, _) = nodes();
    let ip = hb.local_ip.to_string();
    let (lease, guard) = lease("tailnet-port-63", &hb.peer_id, None);
    let host = GameStreamProxy::new_tailnet(hb, lease.clone(), requirements()).unwrap();
    let endpoints = Endpoints::bind(46000);
    let base = endpoints.base;
    // 先绑定最后一条TCP，确保此前三UDP、两TCP失败时均回收。
    let occupied = hn.listen_tcp(Some(&ip), base + 21, 3000).unwrap();
    let (op, _) = operation();
    assert_eq!(
        run(host.open(
            lease.clone(),
            request(
                &lease,
                MediaRole::Host,
                RouteKind::Tailnet,
                "127.0.0.1",
                base,
                101
            ),
            op
        ))
        .err()
        .unwrap()
        .code,
        MediaErrorCode::PortInUse
    );
    for port in &ports(base)[3..] {
        hn.listen_udp(Some(&ip), *port, 3000)
            .unwrap()
            .close()
            .unwrap();
    }
    for port in &ports(base)[..2] {
        hn.listen_tcp(Some(&ip), *port, 3000)
            .unwrap()
            .close()
            .unwrap();
    }
    occupied.close().unwrap();
    let (op, _) = operation();
    let route = run(host.open(
        lease.clone(),
        request(
            &lease,
            MediaRole::Host,
            RouteKind::Tailnet,
            "127.0.0.1",
            base,
            102,
        ),
        op,
    ))
    .unwrap();
    guard.cancel();
    thread::sleep(Duration::from_millis(50));
    assert!(route.validate().is_err());
    run(host.close(route)).unwrap();
    for port in &ports(base)[..3] {
        hn.listen_tcp(Some(&ip), *port, 3000)
            .unwrap()
            .close()
            .unwrap();
    }
    for port in &ports(base)[3..] {
        hn.listen_udp(Some(&ip), *port, 3000)
            .unwrap()
            .close()
            .unwrap();
    }
    run(host.shutdown()).unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
}
