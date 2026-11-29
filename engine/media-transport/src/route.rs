// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::error,
    limits::{index, Counters, DatagramRequirements, MtuPlan, PacketQueue, RouteStatistics},
    ports::{Reservation, UDP},
    quic::Quic,
    runtime::{background, lock, Jobs, Stop, POLL},
    tailnet::{self, TailnetBinding},
    tcp_proxy, udp_proxy,
};
use oreach_media_api::*;
use std::{
    collections::HashMap,
    num::NonZeroU64,
    sync::{
        atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering},
        Arc, Mutex,
    },
};

static NEXT_ROUTE: AtomicU64 = AtomicU64::new(1);
pub(crate) enum Transport {
    Quic(Quic),
    Tailnet(TailnetBinding),
}
#[derive(Default)]
pub(crate) struct Registry {
    entries: Mutex<HashMap<WireMediaId, Arc<RouteState>>>,
    closed: AtomicBool,
}
impl Registry {
    pub fn find(&self, id: WireMediaId) -> Option<Arc<RouteState>> {
        lock(&self.entries).get(&id).cloned()
    }
    pub fn routes(&self) -> Vec<Arc<RouteState>> {
        lock(&self.entries).values().cloned().collect()
    }
}
/// 一份适配器对应一个已批准的认证会话；wire ID在适配器生命周期内不复用。
pub struct GameStreamProxy {
    transport: Arc<Transport>,
    registry: Arc<Registry>,
    lease: Arc<SessionLease>,
    mtu: MtuPlan,
}
impl GameStreamProxy {
    /// 管理器已分离可信媒体控制流；消费剩余唯一入站流和DATAGRAM读者。
    pub fn new_quic_readers(
        session: ornova::MediaSession,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
        accept: ornova::MediaAcceptor,
        packets: ornova::MediaDatagrams,
    ) -> MediaResult<Self> {
        lease.validate()?;
        let mtu = requirements.negotiate_quic(&session, &lease)?;
        let registry = Arc::new(Registry::default());
        let quic = Quic::from_owned_session(session);
        quic.start(accept, packets, Arc::downgrade(&registry))?;
        Ok(Self {
            transport: Arc::new(Transport::Quic(quic)),
            registry,
            lease,
            mtu,
        })
    }

    /// 独占此session的媒体acceptor与DATAGRAM reader；控制流须由管理器另行分发。
    pub fn new_quic(
        session: ornova::MediaSession,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
    ) -> MediaResult<Self> {
        lease.validate()?;
        let mtu = requirements.negotiate_quic(&session, &lease)?;
        let registry = Arc::new(Registry::default());
        let (quic, accept, packets) = Quic::new(session)?;
        quic.start(accept, packets, Arc::downgrade(&registry))?;
        Ok(Self {
            transport: Arc::new(Transport::Quic(quic)),
            registry,
            lease,
            mtu,
        })
    }
    /// Binding由可信管理器从授权peer、真实Node和已确认的端口构造。
    pub fn new_tailnet(
        binding: TailnetBinding,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
    ) -> MediaResult<Self> {
        lease.validate()?;
        if binding.peer_id != lease.descriptor().peer_device_id {
            return Err(error(
                MediaErrorCode::Unauthorized,
                "Tailnet peer不属于业务租约",
            ));
        }
        binding.validate()?;
        // 沿用同一封套；MTU是管理器经真实路径确认的UDP载荷上限。
        let mtu = requirements.negotiate(binding.max_datagram_size)?;
        Ok(Self {
            transport: Arc::new(Transport::Tailnet(binding)),
            registry: Arc::new(Registry::default()),
            lease,
            mtu,
        })
    }
    pub fn mtu_plan(&self) -> MtuPlan {
        self.mtu
    }
    pub fn statistics(&self, route: &RouteLease) -> MediaResult<RouteStatistics> {
        let state = self.owned(route)?;
        let upstream = match &*self.transport {
            Transport::Quic(q) => q.session.dropped_datagrams(),
            _ => 0,
        };
        Ok(state.counters.snapshot(state.descriptor.kind, upstream))
    }
    fn owned(&self, route: &RouteLease) -> MediaResult<Arc<RouteState>> {
        let state = self
            .registry
            .find(route.descriptor().context.wire_media_id)
            .ok_or_else(|| error(MediaErrorCode::StaleHandle, "路由不属于此适配器"))?;
        if &state.descriptor != route.descriptor() {
            return Err(error(MediaErrorCode::StaleHandle, "路由描述符不匹配"));
        }
        Ok(state)
    }
    /// 先close所有route，再停止会话级分发器；不关闭管理器仍持有的MediaSession/Node。
    pub fn shutdown(&self) -> MediaFuture<'_, ()> {
        self.registry.closed.store(true, Ordering::Release);
        let routes = self.registry.routes();
        for state in &routes {
            state.stop.cancel();
        }
        let transport = self.transport.clone();
        background(move || {
            let mut result = Ok(());
            for state in routes {
                if let Err(err) = state.join() {
                    result = Err(err);
                }
            }
            if let Transport::Quic(quic) = &*transport {
                quic.shutdown()?;
            }
            result
        })
    }
}
impl GameStreamRoute for GameStreamProxy {
    fn open(
        &self,
        lease: Arc<SessionLease>,
        request: RouteOpenRequest,
        operation: OperationContext,
    ) -> MediaFuture<'_, Arc<RouteLease>> {
        let registry = self.registry.clone();
        let transport = self.transport.clone();
        let bound = self.lease.clone();
        let mtu = self.mtu;
        background(move || {
            bound.validate()?;
            lease.validate()?;
            request.validate_for(&lease)?;
            if lease.descriptor() != bound.descriptor() {
                return Err(error(
                    MediaErrorCode::Unauthorized,
                    "租约与适配器认证会话不匹配",
                ));
            }
            let kind = match &*transport {
                Transport::Quic(_) => RouteKind::Quic,
                Transport::Tailnet(_) => RouteKind::Tailnet,
            };
            if kind != request.kind {
                return Err(error(
                    MediaErrorCode::InvalidInput,
                    "路由类型与适配器不匹配",
                ));
            }
            if operation.cancellation.is_cancelled() {
                return Err(error(MediaErrorCode::Cancelled, "路由操作已取消"));
            }
            let id = NEXT_ROUTE
                .try_update(Ordering::Relaxed, Ordering::Relaxed, |n| n.checked_add(1))
                .map_err(|_| error(MediaErrorCode::Busy, "路由编号已耗尽"))?;
            let state = Arc::new(RouteState {
                descriptor: RouteDescriptor {
                    schema_version: SchemaVersion,
                    route_id: RouteId(NonZeroU64::new(id).expect("单调非零编号")),
                    context: request.context,
                    kind,
                    endpoint: request.local_endpoint,
                    max_datagram_size: Some(mtu.max_datagram_size as u32),
                },
                role: request.role,
                lease,
                bound,
                operation,
                transport,
                mtu,
                stop: Arc::new(Stop::default()),
                jobs: Jobs::default(),
                close_gate: Mutex::new(()),
                counters: Counters::default(),
                active_tcp: AtomicUsize::new(0),
                incoming: UDP.map(PacketQueue::new),
                outgoing: UDP.map(PacketQueue::new),
                failure: Mutex::new(None),
            });
            {
                let mut entries = lock(&registry.entries);
                if registry.closed.load(Ordering::Acquire) {
                    return Err(error(MediaErrorCode::Cancelled, "路由适配器已关停"));
                }
                if entries.contains_key(&state.descriptor.context.wire_media_id) {
                    return Err(error(
                        MediaErrorCode::StaleGeneration,
                        "认证会话内wire媒体ID禁止复用",
                    ));
                }
                if entries.len() >= 4096
                    || entries.values().filter(|r| !r.stop.is_set()).count() >= 16
                {
                    return Err(error(
                        MediaErrorCode::Busy,
                        "会话路由额度已满，请结束旧认证会话",
                    ));
                }
                // 保留取消后的状态以支持close重试，同时作为旧UDP的ID墓碑。
                entries.insert(state.descriptor.context.wire_media_id, state.clone());
            }
            let result = state.start().and_then(|_| {
                state.check()?;
                let resource = Arc::new(Resource(state.clone()));
                let route = Arc::new(RouteLease::new(state.descriptor.clone(), resource)?);
                route.validate()?;
                Ok(route)
            });
            if result.is_err() {
                state.stop.cancel();
                let _ = state.join();
            }
            result
        })
    }
    fn close(&self, route: Arc<RouteLease>) -> MediaFuture<'_, ()> {
        let state = self.owned(&route);
        if let Ok(state) = &state {
            state.stop.cancel();
        }
        background(move || state?.join())
    }
}
impl Drop for GameStreamProxy {
    fn drop(&mut self) {
        self.registry.closed.store(true, Ordering::Release);
        for state in self.registry.routes() {
            state.stop.cancel();
        }
    }
}
pub(crate) struct RouteState {
    pub descriptor: RouteDescriptor,
    pub role: MediaRole,
    pub lease: Arc<SessionLease>,
    bound: Arc<SessionLease>,
    pub operation: OperationContext,
    pub transport: Arc<Transport>,
    pub mtu: MtuPlan,
    pub stop: Arc<Stop>,
    pub jobs: Jobs,
    close_gate: Mutex<()>,
    pub counters: Counters,
    pub active_tcp: AtomicUsize,
    pub incoming: [PacketQueue; 3],
    pub outgoing: [PacketQueue; 3],
    failure: Mutex<Option<MediaError>>,
}
impl RouteState {
    pub fn check(&self) -> MediaResult<()> {
        if self.stop.is_set()
            || self.operation.cancellation.is_cancelled()
            || self.lease.is_cancelled()
            || self.bound.is_cancelled()
        {
            self.stop.cancel();
            return Err(error(MediaErrorCode::Cancelled, "媒体路由已取消"));
        }
        self.bound.validate()?;
        self.descriptor.context.validate_for(&self.lease)
    }
    pub fn fail(&self, err: MediaError) {
        if !self.stop.is_set() {
            let mut failure = lock(&self.failure);
            if failure.is_none() {
                *failure = Some(err.clone());
                drop(failure);
                self.stop.cancel();
                self.operation
                    .events
                    .emit(&self.descriptor.context, BackendEvent::Error(err));
            }
        }
    }
    pub fn check_payload(&self, channel: MediaChannel, len: usize) -> bool {
        self.check_datagram_limit(channel, len, self.mtu.max_datagram_size)
    }
    fn check_datagram_limit(&self, channel: MediaChannel, len: usize, max: usize) -> bool {
        if len > max.saturating_sub(10) {
            self.counters.oversize[index(channel)].fetch_add(1, Ordering::Relaxed);
            self.fail(error(
                MediaErrorCode::MtuUnsupported,
                format!(
                    "channel={} captured_udp={len} envelope=10 max_datagram={}",
                    channel.wire_id(),
                    max
                ),
            ));
            false
        } else {
            true
        }
    }
    pub fn incoming(&self, channel: MediaChannel, bytes: &[u8]) {
        // QUIC两方向独立探测PMTU；本端发送计划不能裁掉已成功收到的对端大包。
        let max = match &*self.transport {
            Transport::Quic(_) => ornova::transport::MEDIA_DATAGRAM_CAP,
            Transport::Tailnet(binding) => binding.max_datagram_size,
        };
        if !self.stop.is_set() && self.check_datagram_limit(channel, bytes.len(), max) {
            self.incoming[index(channel)].push(bytes.to_vec(), &self.counters);
        }
    }
    fn start(self: &Arc<Self>) -> MediaResult<()> {
        let _starting = lock(&self.close_gate);
        self.check()?;
        // 检查租约撤销与operation取消，唤醒全部socket/队列；不依赖媒体线程返回。
        let state = self.clone();
        self.jobs.spawn(&self.stop, move || {
            while !state.stop.is_set() {
                if let Err(err) = state.check() {
                    state.fail(err);
                    state.stop.cancel();
                    break;
                }
                state.stop.wait(POLL);
            }
            for queue in state.incoming.iter().chain(state.outgoing.iter()) {
                queue.clear();
            }
        })?;
        let reservation = if self.role == MediaRole::Client {
            self.check()?;
            Some(Reservation::bind(&self.descriptor.endpoint)?)
        } else {
            None
        };
        let (tcp, udp) = reservation.map(|r| (r.tcp, r.udp)).unwrap_or_default();
        match &*self.transport {
            Transport::Quic(_) => {
                tcp_proxy::listen_local(self.clone(), tcp)?;
                udp_proxy::start(self.clone(), udp, None)?;
            }
            Transport::Tailnet(binding) => {
                let network = tailnet::prepare(self.clone(), binding)?;
                tcp_proxy::listen_local(self.clone(), tcp)?;
                tailnet::listen_host(self.clone(), network.tcp)?;
                udp_proxy::start(self.clone(), udp, Some(network.udp))?;
            }
        }
        Ok(())
    }
    fn join(&self) -> MediaResult<()> {
        let _gate = lock(&self.close_gate);
        self.stop.cancel();
        let result = self.jobs.join();
        for queue in self.incoming.iter().chain(self.outgoing.iter()) {
            queue.clear();
        }
        result
    }
}
struct Resource(Arc<RouteState>);
impl Cancellation for Resource {
    fn cancel(&self) {
        self.0.stop.cancel();
    }
    fn is_cancelled(&self) -> bool {
        self.0.stop.is_set()
    }
}
impl RouteResource for Resource {
    fn validate(&self, descriptor: &RouteDescriptor) -> MediaResult<()> {
        if descriptor != &self.0.descriptor {
            return Err(error(MediaErrorCode::StaleHandle, "路由描述符不匹配"));
        }
        self.0.check()
    }
}
impl Drop for Resource {
    fn drop(&mut self) {
        self.0.stop.cancel();
    }
}
