// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::io_error;
use oreach_media_api::{LocalGameStreamEndpoint, MediaChannel as Channel, MediaResult};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, UdpSocket};

pub const DEFAULT_BASE_PORT: u16 = 47989;
pub(crate) const TCP: [Channel; 3] = [Channel::Http, Channel::Https, Channel::Rtsp];
pub(crate) const UDP: [Channel; 3] = [Channel::Video, Channel::Control, Channel::Audio];
pub fn default_endpoint() -> LocalGameStreamEndpoint {
    LocalGameStreamEndpoint::from_base(IpAddr::V4(Ipv4Addr::LOCALHOST), DEFAULT_BASE_PORT)
        .expect("固定默认端口有效")
}
pub(crate) fn address(endpoint: &LocalGameStreamEndpoint, channel: Channel) -> SocketAddr {
    let p = &endpoint.ports;
    SocketAddr::new(
        endpoint.address,
        match channel {
            Channel::Http => p.http,
            Channel::Https => p.https,
            Channel::Rtsp => p.rtsp,
            Channel::Video => p.video,
            Channel::Control => p.control,
            Channel::Audio => p.audio,
        },
    )
}
pub(crate) struct Reservation {
    pub tcp: Vec<(Channel, TcpListener)>,
    pub udp: Vec<(Channel, UdpSocket)>,
}
impl Reservation {
    pub fn bind(endpoint: &LocalGameStreamEndpoint) -> MediaResult<Self> {
        endpoint.validate()?;
        let mut result = Self {
            tcp: Vec::new(),
            udp: Vec::new(),
        };
        // 不设置端口复用；任意一步失败时已绑定的整组由 RAII 回收。
        for channel in TCP {
            let socket = TcpListener::bind(address(endpoint, channel)).map_err(io_error)?;
            socket.set_nonblocking(true).map_err(io_error)?;
            result.tcp.push((channel, socket));
        }
        for channel in UDP {
            let socket = UdpSocket::bind(address(endpoint, channel)).map_err(io_error)?;
            socket
                .set_read_timeout(Some(crate::runtime::POLL))
                .map_err(io_error)?;
            socket
                .set_write_timeout(Some(crate::runtime::POLL))
                .map_err(io_error)?;
            result.udp.push((channel, socket));
        }
        Ok(result)
    }
}

/// 固定端口归 route 所有；epoch 借用句柄，停止转发不会释放监听端口。
pub(crate) struct PortBindings {
    pub tcp: Vec<(Channel, std::sync::Arc<TcpListener>)>,
    pub udp: Vec<(Channel, std::sync::Arc<UdpSocket>)>,
    pub tailnet: Option<crate::tailnet::Prepared>,
}
impl PortBindings {
    pub fn bind(state: &std::sync::Arc<crate::route::RouteState>) -> MediaResult<Self> {
        let reservation = if state.role == oreach_media_api::MediaRole::Client {
            Some(Reservation::bind(&state.descriptor.endpoint)?)
        } else {
            None
        };
        let (tcp, udp) = reservation.map(|r| (r.tcp, r.udp)).unwrap_or_default();
        let tailnet = match &*state.transport {
            crate::route::Transport::Tailnet(binding) => {
                Some(crate::tailnet::prepare(state.clone(), binding)?)
            }
            _ => None,
        };
        Ok(Self {
            tcp: tcp
                .into_iter()
                .map(|(c, s)| (c, std::sync::Arc::new(s)))
                .collect(),
            udp: udp
                .into_iter()
                .map(|(c, s)| (c, std::sync::Arc::new(s)))
                .collect(),
            tailnet,
        })
    }
}
impl PortBindings {
    /// 仅在旧 epoch 已 join 时执行；WouldBlock 才表示接收缓冲真正排空。
    pub fn drain_local(&self, state: &crate::route::RouteState) -> MediaResult<()> {
        use crate::{error::error, runtime::IO_BUDGET};
        use oreach_media_api::MediaErrorCode;
        let deadline = std::time::Instant::now() + IO_BUDGET;
        let check = || {
            state.check()?;
            if std::time::Instant::now() >= deadline {
                return Err(error(MediaErrorCode::Timeout, "旧本地路由数据未能排空"));
            }
            Ok(())
        };
        for (_, socket) in &self.udp {
            socket.set_nonblocking(true).map_err(io_error)?;
            let drained = (|| {
                let mut buffer = [0u8; 65536];
                loop {
                    check()?;
                    match socket.recv_from(&mut buffer) {
                        Ok(_) => {}
                        Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => return Ok(()),
                        Err(err) if err.kind() == std::io::ErrorKind::Interrupted => {}
                        Err(err) => return Err(io_error(err)),
                    }
                }
            })();
            let restored = socket.set_nonblocking(false).map_err(io_error);
            drained.and(restored)?;
        }
        for (_, listener) in &self.tcp {
            loop {
                check()?;
                match listener.accept() {
                    Ok((socket, _)) => {
                        let _ = socket.shutdown(std::net::Shutdown::Both);
                    }
                    Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => break,
                    Err(err) if err.kind() == std::io::ErrorKind::Interrupted => {}
                    Err(err) => return Err(io_error(err)),
                }
            }
        }
        Ok(())
    }
}
impl Drop for PortBindings {
    fn drop(&mut self) {
        if let Some(network) = &self.tailnet {
            for (_, listener) in &network.tcp {
                let _ = listener.close();
            }
            for (_, socket) in &network.udp {
                let _ = socket.close();
            }
        }
    }
}
