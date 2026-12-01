// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::{error, io_error},
    limits::PacketQueue,
    ports::{address, PortBindings, UDP},
    route::RouteState,
    runtime::{Hook, Jobs, Stop, POLL},
    tailnet, tcp_proxy, udp_proxy,
};
use oreach_media_api::*;
use std::{
    net::{SocketAddr, UdpSocket},
    sync::{atomic::AtomicUsize, Arc},
};

/// 本轮工作线程及连接取消钩子只持有本轮 Stop；旧取消源永不复位。
pub(crate) struct StreamRouteEpoch {
    pub key: StreamKey,
    pub stop: Arc<Stop>,
    pub jobs: Jobs,
    pub active_tcp: AtomicUsize,
    pub incoming: [PacketQueue; 3],
    pub outgoing: [PacketQueue; 3],
    // 保留旧 host 临时端口，直到下一轮三个端口全部绑定成功。
    pub local: Vec<(MediaChannel, Arc<UdpSocket>)>,
    _session_cancel: Hook,
}
impl StreamRouteEpoch {
    pub fn new(
        state: &RouteState,
        bindings: &PortBindings,
        key: StreamKey,
    ) -> MediaResult<Arc<Self>> {
        state.check()?;
        let mut local = bindings.udp.clone();
        if state.role == MediaRole::Host {
            for channel in UDP {
                state.check()?;
                let socket = UdpSocket::bind(SocketAddr::new(state.descriptor.endpoint.address, 0))
                    .map_err(io_error)?;
                socket
                    .connect(address(&state.descriptor.endpoint, channel))
                    .map_err(io_error)?;
                socket.set_read_timeout(Some(POLL)).map_err(io_error)?;
                socket.set_write_timeout(Some(POLL)).map_err(io_error)?;
                local.push((channel, Arc::new(socket)));
            }
        }
        let stop = Arc::new(Stop::default());
        let cancel = stop.clone();
        let hook = state.stop.hook(move || cancel.cancel());
        Ok(Arc::new(Self {
            key,
            stop,
            jobs: Jobs::default(),
            active_tcp: AtomicUsize::new(0),
            incoming: UDP.map(PacketQueue::new),
            outgoing: UDP.map(PacketQueue::new),
            local,
            _session_cancel: hook,
        }))
    }
    pub fn check(&self, state: &RouteState) -> MediaResult<()> {
        state.check()?;
        if self.stop.is_set() {
            return Err(error(MediaErrorCode::Cancelled, "流路由代次已取消"));
        }
        Ok(())
    }
    pub fn start(self: &Arc<Self>, state: Arc<RouteState>, bindings: &PortBindings) -> MediaResult<()> {
        self.check(&state)?;
        tcp_proxy::listen_local(state.clone(), self.clone(), bindings.tcp.clone())?;
        if let Some(network) = &bindings.tailnet {
            tailnet::listen_host(state.clone(), self.clone(), network.tcp.clone())?;
        }
        udp_proxy::start(
            state,
            self.clone(),
            self.local.clone(),
            bindings.tailnet.as_ref().map(|network| network.udp.clone()),
        )
    }
    pub fn join(&self) -> MediaResult<()> {
        self.stop.cancel();
        for queue in self.incoming.iter().chain(self.outgoing.iter()) {
            queue.clear();
        }
        self.jobs.join()
    }
}
