// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::{error, io_error},
    limits::PacketQueue,
    ports::{address, PortBindings, UDP},
    route::{GameStreamProxy, RouteState},
    runtime::{background, lock, Hook, Jobs, Stop, POLL},
    tailnet, tcp_proxy, udp_proxy,
};
use oreach_media_api::*;
use std::{
    net::{SocketAddr, UdpSocket},
    sync::{atomic::AtomicUsize, Arc, Mutex},
};

/// 只投递连接终止及创建时的 key；管理器按 retiring revision 隔离预期断开。
/// 当前流的意外连接终止仍须完整 Stop，不能忽略所有此类通知。
/// 回调只入队，不得阻塞或重入 route 的 quiesce/close。
pub trait RouteEpochEvents: Send + Sync {
    fn connection_closed(&self, key: &StreamKey, channel: MediaChannel, error: MediaError);
}

/// profile 必须来自批准建立时的真实协商；原构造始终使用 Legacy。
#[derive(Clone, Default)]
pub struct RouteStreamConfig {
    pub(crate) profile: StreamControlProfile,
    pub(crate) events: Option<Arc<dyn RouteEpochEvents>>,
}
impl RouteStreamConfig {
    pub fn negotiated(profile: StreamControlProfile, events: Arc<dyn RouteEpochEvents>) -> Self {
        Self {
            profile,
            events: Some(events),
        }
    }
}

/// 本轮工作线程及连接取消钩子只持有本轮 Stop；旧取消源永不复位。
pub(crate) struct StreamRouteEpoch {
    pub key: StreamKey,
    pub stop: Arc<Stop>,
    pub jobs: Jobs,
    pub active_tcp: AtomicUsize,
    pub incoming: [PacketQueue; 3],
    pub outgoing: [PacketQueue; 3],
    // 保留旧 host 临时端口，直到下一轮三个端口全部绑定成功。
    local: Mutex<Vec<(MediaChannel, Arc<UdpSocket>)>>,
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
        let revision = key.revision;
        let queue = |channel, outgoing| {
            let queue = PacketQueue::for_revision(channel, revision);
            if channel == MediaChannel::Video {
                if let crate::route::Transport::Tailnet(binding) = &*state.transport {
                    let counters = if outgoing {
                        &binding.video.outgoing
                    } else {
                        &binding.video.incoming
                    };
                    return queue.with_tailnet_video(
                        crate::video_queue::startup_capacity(state.mtu.video_packet_size),
                        counters.clone(),
                    );
                }
            }
            queue
        };
        Ok(Arc::new(Self {
            key,
            stop,
            jobs: Jobs::default(),
            active_tcp: AtomicUsize::new(0),
            incoming: UDP.map(|channel| queue(channel, false)),
            outgoing: UDP.map(|channel| queue(channel, true)),
            local: Mutex::new(local),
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
    pub fn start(
        self: &Arc<Self>,
        state: Arc<RouteState>,
        bindings: &PortBindings,
    ) -> MediaResult<()> {
        self.check(&state)?;
        tcp_proxy::listen_local(state.clone(), self.clone(), bindings.tcp.clone())?;
        if let Some(network) = &bindings.tailnet {
            tailnet::listen_host(state.clone(), self.clone(), network.tcp.clone())?;
        }
        udp_proxy::start(
            state,
            self.clone(),
            lock(&self.local).clone(),
            bindings.tailnet.as_ref().map(|network| network.udp.clone()),
        )
    }
    pub fn release_local(&self) {
        lock(&self.local).clear();
    }
    pub fn join(&self) -> MediaResult<()> {
        self.stop.cancel();
        for queue in self.incoming.iter().chain(self.outgoing.iter()) {
            queue.clear();
        }
        self.jobs.join()
    }
}

impl RouteStreamControl for GameStreamProxy {
    fn supported(&self, route: &RouteLease) -> bool {
        self.owned(route).is_ok_and(|state| {
            state.stream.profile == StreamControlProfile::StreamV2 && state.check().is_ok()
        })
    }
    /// 调用方必须先 join 旧 native/session，保证旧本地 UDP 源不再发送。
    fn quiesce(
        &self,
        route: Arc<RouteLease>,
        from: StreamRevision,
    ) -> MediaFuture<'_, RouteQuiescent> {
        let state = self.owned(&route);
        background(move || state?.quiesce_stream(route, from))
    }
    fn activate(
        &self,
        route: Arc<RouteLease>,
        proof: RouteQuiescent,
        key: StreamKey,
    ) -> MediaFuture<'_, ()> {
        let state = self.owned(&route);
        background(move || state?.activate_stream(route, proof, key))
    }
}
impl RouteState {
    fn require_stream_control(&self) -> MediaResult<()> {
        self.check()?;
        if self.stream.profile != StreamControlProfile::StreamV2 {
            return Err(error(
                MediaErrorCode::Unsupported,
                "Legacy 路由不支持流切换",
            ));
        }
        Ok(())
    }
    fn quiesce_stream(
        self: &Arc<Self>,
        route: Arc<RouteLease>,
        from: StreamRevision,
    ) -> MediaResult<RouteQuiescent> {
        let _gate = lock(&self.close_gate);
        self.require_stream_control()?;
        let epoch = self
            .active_epoch()
            .ok_or_else(|| error(MediaErrorCode::InvalidState, "路由没有可回收的活动流"))?;
        if epoch.key.revision != from {
            return Err(error(MediaErrorCode::StaleGeneration, "待回收流代次不匹配"));
        }
        // 关闭 dispatcher/accept 闸门；join 之后才排空固定端口，绝不重置活线程映射。
        epoch.stop.cancel();
        let joined = epoch.join().and_then(|_| {
            let bindings = lock(&self.bindings);
            bindings
                .as_ref()
                .expect("活动路由持有固定端口")
                .drain_local(self)
        });
        if let Err(err) = joined {
            self.fail(err.clone());
            return Err(err);
        }
        self.check()?;
        *lock(&self.quiescent) = Some(from);
        RouteQuiescent::after_join(route, from)
    }
    fn activate_stream(
        self: &Arc<Self>,
        route: Arc<RouteLease>,
        proof: RouteQuiescent,
        key: StreamKey,
    ) -> MediaResult<()> {
        let _gate = lock(&self.close_gate);
        self.require_stream_control()?;
        let from = proof.consume_for(&route, &key)?;
        if key.request_id.is_none() || *lock(&self.quiescent) != Some(from) {
            return Err(error(
                MediaErrorCode::InvalidState,
                "新流缺少请求身份或当前回收证明",
            ));
        }
        let old = lock(&self.epoch)
            .clone()
            .ok_or_else(|| error(MediaErrorCode::InvalidState, "旧流资源已关闭"))?;
        if old.key.revision != from || !old.stop.is_set() {
            return Err(error(MediaErrorCode::StaleGeneration, "回收证明已过期"));
        }
        self.check_current_mtu()?;
        let bindings = lock(&self.bindings);
        let bindings = bindings.as_ref().expect("回收期间保留固定端口");
        // 同时覆盖 quiesce 返回后留在 loopback 内核缓冲的旧数据与待接 TCP。
        bindings.drain_local(self)?;
        let next = StreamRouteEpoch::new(self, bindings, key)?;
        self.check()?;
        *lock(&self.epoch) = Some(next.clone());
        *lock(&self.quiescent) = None;
        // old 保留到新 host 三路临时 socket 全部绑定后，阻止旧端口被立即复用。
        old.release_local();
        drop(old);
        if let Err(err) = next
            .start(self.clone(), bindings)
            .and_then(|_| self.check())
        {
            self.fail(err.clone());
            next.stop.cancel();
            return Err(err);
        }
        Ok(())
    }
}
