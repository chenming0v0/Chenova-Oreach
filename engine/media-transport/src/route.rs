// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    error::error,
    limits::{index, Counters, DatagramRequirements, MtuPlan, RouteStatistics},
    ports::PortBindings,
    quic::Quic,
    runtime::{background, lock, Jobs, Stop, POLL},
    stream_epoch::{RouteStreamConfig, StreamRouteEpoch},
    tailnet::TailnetBinding,
};
use oreach_media_api::*;
use std::{
    collections::HashMap,
    num::NonZeroU64,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex, Weak,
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
    requirements: DatagramRequirements,
    stream: RouteStreamConfig,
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
        Self::new_quic_readers_with_stream_control(
            session,
            lease,
            requirements,
            accept,
            packets,
            RouteStreamConfig::default(),
        )
    }
    /// 仅在批准时已协商 profile 后装配；切换期间保持同一配置和读者。
    pub fn new_quic_readers_with_stream_control(
        session: ornova::MediaSession,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
        accept: ornova::MediaAcceptor,
        packets: ornova::MediaDatagrams,
        stream: RouteStreamConfig,
    ) -> MediaResult<Self> {
        lease.validate()?;
        let mtu = requirements.negotiate_quic(&session, &lease, stream.profile)?;
        let registry = Arc::new(Registry::default());
        let quic = Quic::from_owned_session(session);
        quic.start(accept, packets, Arc::downgrade(&registry), stream.profile)?;
        Ok(Self {
            transport: Arc::new(Transport::Quic(quic)),
            registry,
            lease,
            mtu,
            requirements,
            stream,
        })
    }

    /// 独占此session的媒体acceptor与DATAGRAM reader；控制流须由管理器另行分发。
    pub fn new_quic(
        session: ornova::MediaSession,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
    ) -> MediaResult<Self> {
        Self::new_quic_with_stream_control(
            session,
            lease,
            requirements,
            RouteStreamConfig::default(),
        )
    }
    /// 仅在批准时已协商 profile 后装配；切换期间保持同一配置和读者。
    pub fn new_quic_with_stream_control(
        session: ornova::MediaSession,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
        stream: RouteStreamConfig,
    ) -> MediaResult<Self> {
        lease.validate()?;
        let mtu = requirements.negotiate_quic(&session, &lease, stream.profile)?;
        let registry = Arc::new(Registry::default());
        let (quic, accept, packets) = Quic::new(session)?;
        quic.start(accept, packets, Arc::downgrade(&registry), stream.profile)?;
        Ok(Self {
            transport: Arc::new(Transport::Quic(quic)),
            registry,
            lease,
            mtu,
            requirements,
            stream,
        })
    }
    /// Binding由可信管理器从授权peer、真实Node和已确认的端口构造。
    pub fn new_tailnet(
        binding: TailnetBinding,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
    ) -> MediaResult<Self> {
        Self::new_tailnet_with_stream_control(
            binding,
            lease,
            requirements,
            RouteStreamConfig::default(),
        )
    }
    /// 仅在批准时已协商 profile 后装配；切换期间保持同一配置和读者。
    pub fn new_tailnet_with_stream_control(
        binding: TailnetBinding,
        lease: Arc<SessionLease>,
        requirements: DatagramRequirements,
        stream: RouteStreamConfig,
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
        let mtu = requirements.negotiate_for(binding.max_datagram_size, stream.profile)?;
        Ok(Self {
            transport: Arc::new(Transport::Tailnet(binding)),
            registry: Arc::new(Registry::default()),
            lease,
            mtu,
            requirements,
            stream,
        })
    }
    pub fn mtu_plan(&self) -> MtuPlan {
        self.mtu
    }
    /// prepare 阶段调用；按当前真实路径拒绝不足的固定 packet_size，保持旧流。
    pub fn check_stream_mtu(&self, route: &RouteLease) -> MediaResult<MtuPlan> {
        self.owned(route)?.check_current_mtu()
    }
    pub fn statistics(&self, route: &RouteLease) -> MediaResult<RouteStatistics> {
        let state = self.owned(route)?;
        let upstream = match &*self.transport {
            Transport::Quic(q) => q.session.dropped_datagrams(),
            _ => 0,
        };
        Ok(state.counters.snapshot(state.descriptor.kind, upstream))
    }
    pub(crate) fn owned(&self, route: &RouteLease) -> MediaResult<Arc<RouteState>> {
        let state = self
            .registry
            .find(route.descriptor().context.wire_media_id)
            .ok_or_else(|| error(MediaErrorCode::StaleHandle, "路由不属于此适配器"))?;
        if &state.descriptor != route.descriptor()
            || !std::ptr::eq(lock(&state.identity).as_ptr(), route)
        {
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
        let requirements = self.requirements;
        let stream = self.stream.clone();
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
                requirements,
                stream,
                registry: Arc::downgrade(&registry),
                identity: Mutex::new(Weak::new()),
                quiescent: Mutex::new(None),
                stop: Arc::new(Stop::default()),
                jobs: Jobs::default(),
                close_gate: Mutex::new(()),
                counters: Counters::default(),
                bindings: Mutex::new(None),
                epoch: Mutex::new(None),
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
                *lock(&state.identity) = Arc::downgrade(&route);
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
    requirements: DatagramRequirements,
    pub stream: RouteStreamConfig,
    registry: Weak<Registry>,
    identity: Mutex<Weak<RouteLease>>,
    pub quiescent: Mutex<Option<StreamRevision>>,
    pub stop: Arc<Stop>,
    pub jobs: Jobs,
    pub close_gate: Mutex<()>,
    pub counters: Counters,
    pub bindings: Mutex<Option<PortBindings>>,
    pub epoch: Mutex<Option<Arc<StreamRouteEpoch>>>,
    failure: Mutex<Option<MediaError>>,
}
impl RouteState {
    pub fn check(&self) -> MediaResult<()> {
        if self.stop.is_set()
            || self
                .registry
                .upgrade()
                .is_none_or(|registry| registry.closed.load(Ordering::Acquire))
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
    pub fn check_current_mtu(&self) -> MediaResult<MtuPlan> {
        self.check()?;
        let max = match &*self.transport {
            Transport::Quic(quic) => quic
                .session
                .max_datagram_size()
                .map_err(crate::error::ornova_error)?,
            Transport::Tailnet(binding) => {
                binding.validate()?;
                binding.max_datagram_size
            }
        };
        self.requirements.negotiate_for(max, self.stream.profile)
    }
    pub fn epoch_for(
        &self,
        profile: StreamControlProfile,
        revision: StreamRevision,
    ) -> Option<Arc<StreamRouteEpoch>> {
        if profile != self.stream.profile {
            return None;
        }
        self.active_epoch()
            .filter(|epoch| epoch.key.revision == revision && epoch.check(self).is_ok())
    }
    pub fn check_payload(&self, channel: MediaChannel, len: usize) -> bool {
        self.check_datagram_limit(channel, len, self.mtu.max_datagram_size)
    }
    fn check_datagram_limit(&self, channel: MediaChannel, len: usize, max: usize) -> bool {
        let envelope = crate::limits::envelope_bytes(self.stream.profile);
        if len > max.saturating_sub(envelope) {
            self.counters.oversize[index(channel)].fetch_add(1, Ordering::Relaxed);
            self.fail(error(
                MediaErrorCode::MtuUnsupported,
                format!(
                    "channel={} captured_udp={len} envelope={envelope} max_datagram={}",
                    channel.wire_id(),
                    max
                ),
            ));
            false
        } else {
            true
        }
    }
    pub fn incoming(&self, epoch: &StreamRouteEpoch, channel: MediaChannel, bytes: &[u8]) {
        // QUIC两方向独立探测PMTU；本端发送计划不能裁掉已成功收到的对端大包。
        let max = match &*self.transport {
            Transport::Quic(_) => ornova::transport::MEDIA_DATAGRAM_CAP,
            Transport::Tailnet(binding) => binding.max_datagram_size,
        };
        if epoch.check(self).is_ok() && self.check_datagram_limit(channel, bytes.len(), max) {
            epoch.incoming[index(channel)].push(bytes.to_vec(), &self.counters);
        }
    }
    pub fn active_epoch(&self) -> Option<Arc<StreamRouteEpoch>> {
        lock(&self.epoch)
            .as_ref()
            .filter(|epoch| !epoch.stop.is_set())
            .cloned()
    }
    fn start(self: &Arc<Self>) -> MediaResult<()> {
        let _starting = lock(&self.close_gate);
        self.check()?;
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
        })?;
        let bindings = PortBindings::bind(self)?;
        let epoch = StreamRouteEpoch::new(
            self,
            &bindings,
            StreamKey {
                context: self.descriptor.context.clone(),
                request_id: None,
                revision: NonZeroU64::new(1).expect("初始流代次"),
            },
        )?;
        *lock(&self.epoch) = Some(epoch.clone());
        // 即使工作线程启动中途失败，close 仍拥有固定端口和部分启动的 epoch。
        *lock(&self.bindings) = Some(bindings);
        let bindings = lock(&self.bindings);
        epoch.start(self.clone(), bindings.as_ref().expect("固定端口已登记"))
    }
    fn join(&self) -> MediaResult<()> {
        self.stop.cancel();
        let _gate = lock(&self.close_gate);
        *lock(&self.quiescent) = None;
        let epoch = lock(&self.epoch).take();
        let result = epoch.as_ref().map_or(Ok(()), |epoch| epoch.join());
        let monitor = self.jobs.join();
        if let Some(epoch) = &epoch {
            epoch.release_local();
        }
        drop(epoch);
        lock(&self.bindings).take();
        result.and(monitor)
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
    fn set_video_bitrate(&self, kbps: u32) {
        if self.0.descriptor.kind == RouteKind::Tailnet {
            if let Some(epoch) = self.0.active_epoch() {
                let cap = crate::video_queue::video_capacity(kbps, self.0.mtu.video_packet_size);
                let i = index(MediaChannel::Video);
                epoch.incoming[i].set_capacity(cap);
                epoch.outgoing[i].set_capacity(cap);
            }
        }
    }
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
