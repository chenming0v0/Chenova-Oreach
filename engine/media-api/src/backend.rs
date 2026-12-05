// SPDX-License-Identifier: AGPL-3.0-only
use crate::*;
use std::{future::Future, pin::Pin, sync::Arc};
use zeroize::Zeroizing;

pub type MediaResult<T> = Result<T, MediaError>;
pub type MediaFuture<'a, T> = Pin<Box<dyn Future<Output = MediaResult<T>> + Send + 'a>>;

/// cancel 必须快速返回并唤醒等待；已取消的对象不能复位用于下一轮。
pub trait Cancellation: Send + Sync {
    fn cancel(&self);
    fn is_cancelled(&self) -> bool;
}

/// 由35/最终装配持有认证会话实现；在打开 socket、提交 PIN、输入前再次核验。
pub trait LeaseGuard: Cancellation {
    fn validate(&self, descriptor: &LeaseDescriptor) -> MediaResult<()>;
}

/// 描述符不是授权凭据；只有本机认证会话登记表可以提供有效 guard。
/// 不实现 Deserialize，远端 JSON 不能直接构造可用租约。
pub struct SessionLease {
    descriptor: LeaseDescriptor,
    guard: Arc<dyn LeaseGuard>,
}
impl SessionLease {
    pub fn from_authenticated(
        descriptor: LeaseDescriptor,
        guard: Arc<dyn LeaseGuard>,
    ) -> MediaResult<Self> {
        guard.validate(&descriptor)?;
        Ok(Self { descriptor, guard })
    }
    pub fn descriptor(&self) -> &LeaseDescriptor {
        &self.descriptor
    }
    pub fn validate(&self) -> MediaResult<()> {
        self.guard.validate(&self.descriptor)
    }
    pub fn is_cancelled(&self) -> bool {
        self.guard.is_cancelled()
    }
}

pub trait BackendEvents: Send + Sync {
    /// 仅投递或合并统计；不能在回调中重入 stop、销毁对象或阻塞等待管理器。
    /// 队列须为终结/错误事件保留容量，统计事件可合并。
    fn emit(&self, context: &MediaContext, event: BackendEvent);
}
#[derive(Clone, Debug)]
pub enum BackendEvent {
    ConnectionStarted,
    IdrRequested,
    HostActive,
    PairingSubmitted {
        attempt_id: String,
    },
    PairingVerified {
        attempt_id: String,
        result: MediaResult<()>,
    },
    ApplicationSelected(Application),
    FrameDecoded {
        frame_index: u64,
        pts_us: u64,
    },
    /// 只有呈现线程或 MediaCodec OnFrameRenderedListener 可以产生此事件。
    FramePresented {
        frame_index: u64,
        pts_us: u64,
        monotonic_us: u64,
    },
    AudioPlayed {
        cumulative_frames: u64,
        monotonic_us: u64,
    },
    Statistics(MediaStatistics),
    Error(MediaError),
    StopRequested(StopReason),
}
#[derive(Clone)]
pub struct OperationContext {
    pub operation_id: OperationId,
    pub cancellation: Arc<dyn Cancellation>,
    pub events: Arc<dyn BackendEvents>,
}

pub struct HostPrepare {
    pub context: MediaContext,
    pub lease: Arc<SessionLease>,
    pub endpoint: LocalGameStreamEndpoint,
    pub options: HostOptions,
}
pub trait HostBackend: Send + Sync {
    fn capabilities(&self) -> RoleCapabilities;
    fn prepare(
        &self,
        request: HostPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, HostPrepared>;
    /// 先建立 attempt 关联和 pending/stdout 监听；不得等待 getservercert 才返回 armed。
    fn arm_pairing(
        &self,
        lease: Arc<SessionLease>,
        attempt: AttemptKey,
        request: PairPrepare,
        operation: OperationContext,
    ) -> MediaFuture<'_, ()>;
    /// 等待实际 pending/无换行提示后提交；已有身份的完成消息可直接结束等待。
    /// 等待期间必须能处理完成与停止；最终验证结果以 PairingVerified 事件为准。
    fn submit_pairing_pin(
        &self,
        lease: Arc<SessionLease>,
        request: PairingPin,
        operation: OperationContext,
    ) -> MediaFuture<'_, ()>;
    /// 快速打断；Windows 后续 stop/重启须排空旧 stdin，再允许下一 attempt。
    fn cancel_pairing(&self, attempt: &AttemptKey) -> MediaResult<()>;
    fn interrupt(&self, context: &MediaContext);
    /// 即使 prepare 失败或尚在进行，也必须可停止；返回前完成 join/Projection/进程回收。
    fn stop(&self, context: MediaContext, reason: StopReason) -> MediaFuture<'_, ()>;
}

/// 02拥有监听器和工作线程；最后一个引用 Drop 仅可发取消，不代替 close 的 join。
pub trait RouteResource: Cancellation {
    fn validate(&self, descriptor: &RouteDescriptor) -> MediaResult<()>;
}
pub struct RouteLease {
    descriptor: RouteDescriptor,
    resource: Arc<dyn RouteResource>,
}
impl RouteLease {
    pub fn new(descriptor: RouteDescriptor, resource: Arc<dyn RouteResource>) -> MediaResult<Self> {
        descriptor.endpoint.validate()?;
        resource.validate(&descriptor)?;
        Ok(Self {
            descriptor,
            resource,
        })
    }
    pub fn descriptor(&self) -> &RouteDescriptor {
        &self.descriptor
    }
    pub fn validate(&self) -> MediaResult<()> {
        self.resource.validate(&self.descriptor)
    }
    pub fn cancel(&self) {
        self.resource.cancel();
    }
}
pub trait GameStreamRoute: Send + Sync {
    fn open(
        &self,
        lease: Arc<SessionLease>,
        request: RouteOpenRequest,
        operation: OperationContext,
    ) -> MediaFuture<'_, Arc<RouteLease>>;
    fn close(&self, route: Arc<RouteLease>) -> MediaFuture<'_, ()>;
}

pub struct ClientStart {
    pub context: MediaContext,
    pub lease: Arc<SessionLease>,
    pub route: Arc<RouteLease>,
    pub offer: MediaOffer,
    pub options: StreamOptions,
    pub surface_id: SurfaceId,
}
pub trait ClientBackend: Send + Sync {
    fn capabilities(&self) -> RoleCapabilities;
    /// 调用前已分配 media_id；返回同一 ID，不表示实际呈现。
    fn start(
        &self,
        request: ClientStart,
        operation: OperationContext,
    ) -> MediaFuture<'_, MediaSessionId>;
    fn input(&self, request: &InputBatchRequest) -> MediaResult<InputAccepted>;
    /// 必须能与 start 并发，连通 LiInterruptConnection 及 HTTP/配对取消。
    fn interrupt(&self, context: &MediaContext);
    fn stop(&self, context: MediaContext, reason: StopReason) -> MediaFuture<'_, ()>;
}

/// 01 通过单独的认证控制流收发；send 成功只表示排入该流。
/// recv 读取管理器按 context/attempt 分发的邮箱；底层认证流仍只有管理器一个 reader。
/// 每个 attempt 邮箱只允许该后台配对操作一个消费者。
pub trait PairingControl: Send + Sync {
    fn send(&self, lease: Arc<SessionLease>, message: PairingMessage) -> MediaFuture<'_, ()>;
    fn recv(
        &self,
        lease: Arc<SessionLease>,
        context: MediaContext,
        attempt_id: String,
        cancellation: Arc<dyn Cancellation>,
    ) -> MediaFuture<'_, PairingMessage>;
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VideoSubmit {
    Accepted,
    NeedIdr,
}
#[derive(Clone, Debug)]
pub struct VideoFormat {
    pub codec: VideoCodec,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bit_depth: u8,
    pub hdr: bool,
    pub colorspace: u32,
}
pub struct VideoAccessUnit<'a> {
    pub bytes: &'a [u8],
    pub frame_index: u64,
    pub pts_us: u64,
    pub receive_monotonic_us: u64,
    pub enqueue_monotonic_us: u64,
    pub key_frame: bool,
    pub hdr: bool,
    pub colorspace: u32,
}
#[derive(Clone, Debug)]
pub struct OpusFormat {
    pub sample_rate: u32,
    pub channels: u32,
    pub streams: u32,
    pub coupled_streams: u32,
    pub samples_per_frame: u32,
    pub channel_mask: u32,
    pub mapping: [u8; 8],
}
pub struct OpusPacket<'a> {
    pub bytes: &'a [u8],
    pub sequence: u64,
    pub receive_monotonic_us: u64,
}
pub trait VideoSink: Send + Sync {
    fn setup(&self, format: VideoFormat) -> MediaResult<()>;
    fn start(&self) -> MediaResult<()>;
    /// 完整访问单元在返回前复制；禁止借用上游 DECODE_UNIT 跨回调保存。
    fn submit(&self, unit: VideoAccessUnit<'_>) -> MediaResult<VideoSubmit>;
    fn stop(&self);
    /// 无新 submit 后调用；等待渲染/解码线程及回调全部停止。
    fn cleanup(&self) -> MediaResult<()>;
}
pub trait AudioSink: Send + Sync {
    fn setup(&self, format: OpusFormat) -> MediaResult<()>;
    fn start(&self) -> MediaResult<()>;
    fn submit(&self, packet: OpusPacket<'_>) -> MediaResult<()>;
    fn stop(&self);
    fn cleanup(&self) -> MediaResult<()>;
}

/// 命名空间固定 gamestream/v1/<peer_device_id>/，与 QUIC 身份、Onexus pin 分离。
pub trait PairingSecretStore: Send + Sync {
    fn read(&self, key: &str) -> MediaResult<Option<Zeroizing<Vec<u8>>>>;
    fn write(&self, key: &str, value: &[u8]) -> MediaResult<()>;
    fn remove(&self, key: &str) -> MediaResult<()>;
}
