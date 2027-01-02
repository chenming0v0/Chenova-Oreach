// SPDX-License-Identifier: AGPL-3.0-only
use super::client_endpoint;
use oreach_media_api::LocalGameStreamEndpoint;
use std::net::Ipv4Addr;

#[test]
fn client_endpoint_preserves_offer_base_and_all_six_ports() {
    for base in [6, 47989, 50000, 65514] {
        let endpoint = client_endpoint(base).unwrap();
        endpoint.validate().unwrap();
        assert_eq!(endpoint.base_port, base);
        let ports = endpoint.ports;
        assert_eq!(
            [
                ports.http,
                ports.https,
                ports.rtsp,
                ports.video,
                ports.control,
                ports.audio,
            ],
            [base, base - 5, base + 21, base + 9, base + 10, base + 11]
        );
    }
}

#[cfg(not(target_os = "windows"))]
#[test]
fn non_windows_client_keeps_original_loopback_endpoint() {
    for base in [47989, 50000] {
        assert_eq!(
            client_endpoint(base).unwrap(),
            LocalGameStreamEndpoint::from_base(Ipv4Addr::LOCALHOST.into(), base).unwrap()
        );
    }
}

#[cfg(target_os = "windows")]
#[test]
fn windows_client_and_host_bind_all_six_channels_together() {
    use std::net::{IpAddr, SocketAddr, TcpListener, UdpSocket};

    let host = LocalGameStreamEndpoint::from_base(Ipv4Addr::LOCALHOST.into(), 47989).unwrap();
    let client = client_endpoint(host.base_port).unwrap();
    assert_eq!(client.address, IpAddr::V4(Ipv4Addr::new(127, 0, 0, 2)));
    assert_eq!(client.ports, host.ports);
    let mut tcp = Vec::new();
    let mut udp = Vec::new();
    // 保持 host 的整组六通道存活，再绑定生产 client 端点；不启用端口复用。
    for endpoint in [&host, &client] {
        let ports = &endpoint.ports;
        for port in [ports.http, ports.https, ports.rtsp] {
            let address = SocketAddr::new(endpoint.address, port);
            let socket = TcpListener::bind(address).expect("同机两角色 TCP 端点应可同时绑定");
            assert_eq!(socket.local_addr().unwrap(), address);
            tcp.push(socket);
        }
        for port in [ports.video, ports.control, ports.audio] {
            let address = SocketAddr::new(endpoint.address, port);
            let socket = UdpSocket::bind(address).expect("同机两角色 UDP 端点应可同时绑定");
            assert_eq!(socket.local_addr().unwrap(), address);
            udp.push(socket);
        }
    }
    assert_eq!(tcp.len(), 6);
    assert_eq!(udp.len(), 6);
}

#[test]
fn cancelled_start_preserves_existing_root_error() {
    use oreach_media_api::{MediaErrorCode, MediaStage};

    let root = super::failure(
        MediaErrorCode::Unsupported,
        MediaStage::Pairing,
        "unsupported",
    );
    let (result, emit_error) = super::resolve_start_result(Ok(()), true, Some(&root));
    assert_eq!(result.unwrap_err(), root);
    assert!(!emit_error);

    let (result, emit_error) = super::resolve_start_result(Ok(()), true, None);
    let err = result.unwrap_err();
    assert_eq!(err.code, MediaErrorCode::Cancelled);
    assert_eq!(err.stage, MediaStage::Request);
    assert!(emit_error);
}
