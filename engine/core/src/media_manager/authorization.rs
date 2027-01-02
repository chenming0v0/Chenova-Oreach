// SPDX-License-Identifier: AGPL-3.0-only
use super::{control::ControlWire, failure};
use oreach_media_api::*;
use ornova::{
    CancelHandle, DirectListener, DirectSession, Grant, Identity, MediaAcceptor, MediaDatagrams,
    MediaSession,
};
use std::{
    net::{IpAddr, SocketAddr},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::Duration,
};

/// 只通过真实mTLS会话及本地明确批准构造；不接受外部SessionLease/guard。
pub struct ApprovedMedia {
    pub(crate) lease: Arc<SessionLease>,
    pub(crate) guard: Arc<Authorization>,
    pub(crate) wire: Arc<ControlWire>,
    route: RouteTransport,
    role: MediaRole,
}
pub struct RouteTransport {
    pub session: MediaSession,
    pub incoming: MediaRouteAcceptor,
    pub datagrams: MediaDatagrams,
    pub lease: Arc<SessionLease>,
}
impl RouteTransport {
    pub fn media_control_profile(&self) -> StreamControlProfile {
        match self.session.media_control_profile() {
            ornova::MediaControlProfile::Legacy => StreamControlProfile::Legacy,
            ornova::MediaControlProfile::StreamV2 => StreamControlProfile::StreamV2,
        }
    }
}
pub(crate) struct Authorization {
    descriptor: LeaseDescriptor,
    media: Option<MediaSession>,
    tailnet: Option<Arc<crate::tailnet_media::session::Session>>,
    revoked: AtomicBool,
    control: Option<crate::control_plane::AuthenticatedSessionRef>,
}
impl Authorization {
    pub(crate) fn tailnet(session: Arc<crate::tailnet_media::session::Session>) -> Self {
        Self {
            descriptor: session.descriptor(),
            media: None,
            tailnet: Some(session),
            revoked: AtomicBool::new(false),
            control: None,
        }
    }
    pub(crate) fn close(&self) -> MediaResult<()> {
        self.cancel();
        if let Some(media) = &self.media {
            media.close().map_err(transport_error)?;
        }
        Ok(())
    }
}
impl Cancellation for Authorization {
    fn cancel(&self) {
        self.revoked.store(true, Ordering::Release);
        if let Some(media) = &self.media {
            media.cancel_handle().cancel();
        }
        if let Some(tailnet) = &self.tailnet {
            tailnet.cancel();
        }
    }
    fn is_cancelled(&self) -> bool {
        self.revoked.load(Ordering::Acquire)
            || self.media.as_ref().is_some_and(MediaSession::is_closed)
            || self.tailnet.as_ref().is_some_and(|s| s.is_cancelled())
            || self.control.as_ref().is_some_and(|r| r.validate().is_err())
    }
}
impl LeaseGuard for Authorization {
    fn validate(&self, descriptor: &LeaseDescriptor) -> MediaResult<()> {
        if descriptor != &self.descriptor
            || self.is_cancelled()
            || self
                .tailnet
                .as_ref()
                .is_some_and(|s| s.validate(descriptor).is_err())
        {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "媒体批准已失效或世代不匹配",
            ));
        }
        Ok(())
    }
}
impl ApprovedMedia {
    /// 本机可信批准入口：expected_peer必须来自用户确认的邀请/设备，不能取自当前session后自证。
    /// initial generation固定1；每次重新批准建立新的认证session，禁止在同session提升诊断权限。
    /// 此方法包含控制流所有权登记，须在后台线程调用；双方在路由启动前调用。
    pub fn from_authenticated(
        direct: DirectSession,
        expected_peer: [u8; 32],
        user_confirmed: bool,
        initiator: bool,
        timeout: Duration,
    ) -> MediaResult<Self> {
        if !user_confirmed
            || direct.grant() != Grant::MediaSession
            || direct.peer_public_key() != expected_peer
        {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "必须独立批准媒体权限并核对对端公钥",
            ));
        }
        Self::build(direct, initiator, timeout, None)
    }
    pub(crate) fn from_control_plane(
        direct: DirectSession,
        reference: crate::control_plane::AuthenticatedSessionRef,
        initiator: bool,
    ) -> MediaResult<Self> {
        if reference.validate().is_err()
            || reference.grant() != "media_session"
            || direct.grant() != Grant::MediaSession
            || direct.session_id() != reference.session_id()
            || direct.peer_public_key() != reference.peer_public_key()
            || direct.peer_device_id() != reference.peer_device_id()
        {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "控制面批准与真实传输不一致",
            ));
        }
        Self::build(direct, initiator, Duration::from_secs(3), Some(reference))
    }
    fn build(
        direct: DirectSession,
        initiator: bool,
        timeout: Duration,
        control: Option<crate::control_plane::AuthenticatedSessionRef>,
    ) -> MediaResult<Self> {
        let descriptor = LeaseDescriptor {
            id: direct.session_id(),
            peer_device_id: direct.peer_device_id(),
            generation: Generation(std::num::NonZeroU64::new(1).unwrap()),
        };
        let profile = match direct.media_control_profile() {
            ornova::MediaControlProfile::Legacy => StreamControlProfile::Legacy,
            ornova::MediaControlProfile::StreamV2 => StreamControlProfile::StreamV2,
        };
        let media = direct.into_media().map_err(transport_error)?;
        let result = (|| {
            let incoming = media.take_acceptor().map_err(transport_error)?;
            let datagrams = media.take_datagrams().map_err(transport_error)?;
            // host发出的第一条双向流是offer及配对控制流；其首字节仍是冻结的u32长度头。
            // host准备好后发送真实offer，client读者分离该流并将剩余acceptor交给路由owner。
            let route_incoming = MediaRouteAcceptor::empty();
            let wire = if !initiator {
                let stream = media.open_bi(timeout).map_err(transport_error)?;
                route_incoming.install(incoming);
                ControlWire::outgoing(stream, profile)
            } else {
                ControlWire::incoming(incoming, route_incoming.clone(), profile)
            };
            let guard = Arc::new(Authorization {
                descriptor: descriptor.clone(),
                media: Some(media.clone()),
                tailnet: None,
                revoked: AtomicBool::new(false),
                control,
            });
            let lease = Arc::new(SessionLease::from_authenticated(descriptor, guard.clone())?);
            Ok(Self {
                role: if initiator {
                    MediaRole::Client
                } else {
                    MediaRole::Host
                },
                lease: lease.clone(),
                guard,
                wire: Arc::new(wire),
                route: RouteTransport {
                    session: media.clone(),
                    incoming: route_incoming,
                    datagrams,
                    lease,
                },
            })
        })();
        if result.is_err() {
            let _ = media.close();
        }
        result
    }
    pub fn descriptor(&self) -> &LeaseDescriptor {
        self.lease.descriptor()
    }
    pub(crate) fn split(
        self,
    ) -> (
        Arc<SessionLease>,
        Arc<Authorization>,
        Arc<ControlWire>,
        RouteTransport,
        MediaRole,
    ) {
        (self.lease, self.guard, self.wire, self.route, self.role)
    }
}
/// 独立媒体邀请；创建就是本地明确批准，拒绝没有确认或没有固定peer的调用。
pub struct ManualMediaInvitation {
    listener: DirectListener,
    expected_peer: [u8; 32],
}
impl ManualMediaInvitation {
    fn require_remote(identity: &Identity, expected_peer: [u8; 32]) -> MediaResult<()> {
        if identity.public_key() == expected_peer {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                MediaStage::Authorization,
                "不能远控本机",
            ));
        }
        Ok(())
    }

    pub fn create(
        identity: Identity,
        bind: SocketAddr,
        advertise: Option<IpAddr>,
        expected_peer: [u8; 32],
        user_confirmed: bool,
    ) -> MediaResult<Self> {
        if !user_confirmed {
            return Err(failure(
                MediaErrorCode::PermissionRequired,
                MediaStage::Authorization,
                "尚未明确批准媒体邀请",
            ));
        }
        Self::require_remote(&identity, expected_peer)?;
        Ok(Self {
            listener: DirectListener::bind_with_grant_profile(
                identity,
                bind,
                advertise,
                Some(expected_peer),
                Grant::MediaSession,
                ornova::MediaControlProfile::StreamV2,
            )
            .map_err(transport_error)?,
            expected_peer,
        })
    }
    pub fn invite(&self) -> MediaResult<String> {
        self.listener.invite().map_err(transport_error)
    }
    pub fn cancel_handle(&self) -> CancelHandle {
        self.listener.cancel_handle()
    }
    pub fn accept(&mut self, timeout: Duration) -> MediaResult<ApprovedMedia> {
        let direct = self.listener.accept(timeout).map_err(transport_error)?;
        ApprovedMedia::from_authenticated(direct, self.expected_peer, true, false, timeout)
    }
    pub fn connect(
        identity: Identity,
        invite: &str,
        expected_peer: [u8; 32],
        user_confirmed: bool,
        cancel: CancelHandle,
        timeout: Duration,
    ) -> MediaResult<ApprovedMedia> {
        if !user_confirmed {
            return Err(failure(
                MediaErrorCode::PermissionRequired,
                MediaStage::Authorization,
                "尚未明确批准媒体连接",
            ));
        }
        Self::require_remote(&identity, expected_peer)?;
        let direct = DirectSession::connect_with_grant_profile_cancellable(
            identity,
            invite,
            timeout,
            Some(expected_peer),
            cancel,
            Grant::MediaSession,
            ornova::MediaControlProfile::StreamV2,
        )
        .map_err(transport_error)?;
        ApprovedMedia::from_authenticated(direct, expected_peer, true, true, timeout)
    }
}
pub(crate) fn transport_error(error: ornova::Error) -> MediaError {
    let code = match error {
        ornova::Error::Timeout => MediaErrorCode::Timeout,
        ornova::Error::Cancelled => MediaErrorCode::Cancelled,
        ornova::Error::AuthorizationDenied => MediaErrorCode::Unauthorized,
        _ => MediaErrorCode::TransportClosed,
    };
    failure(code, MediaStage::Authorization, "认证媒体通道不可用")
}

/// 02的入站路由线程取得唯一acceptor；client在取到可信offer后才允许start。
/// 首个控制流由host的真实offer启动；之后路由线程才开始accept业务流。
#[derive(Clone)]
pub struct MediaRouteAcceptor(Arc<std::sync::Mutex<Option<MediaAcceptor>>>);
impl MediaRouteAcceptor {
    fn empty() -> Self {
        Self(Arc::new(std::sync::Mutex::new(None)))
    }
    pub(crate) fn install(&self, incoming: MediaAcceptor) {
        *self.0.lock().unwrap() = Some(incoming);
    }
    pub fn take(
        &self,
        timeout: Duration,
        cancellation: &dyn Cancellation,
    ) -> MediaResult<MediaAcceptor> {
        let deadline = std::time::Instant::now() + timeout;
        loop {
            if cancellation.is_cancelled() {
                return Err(failure(
                    MediaErrorCode::Cancelled,
                    MediaStage::Route,
                    "等待路由读者已取消",
                ));
            }
            if let Some(incoming) = self.0.lock().unwrap().take() {
                return Ok(incoming);
            }
            if std::time::Instant::now() >= deadline {
                return Err(failure(
                    MediaErrorCode::Timeout,
                    MediaStage::Route,
                    "等待配对控制流分离超时",
                ));
            }
            std::thread::sleep(Duration::from_millis(5));
        }
    }
}
