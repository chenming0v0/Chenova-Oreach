// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    authorization::Job,
    error,
    paths::Paths,
    route::RouteSlot,
    secrets::Store,
    virtual_display::{Lease as VirtualDisplayLease, Package as VirtualDisplayPackage},
    PlatformMediaSecrets,
};
use crate::EngineError;
use oreach_core::media::{HostHooks, MediaAdapters, MediaManager, RouteTransport};
use oreach_host_windows::{HostPaths, SuperScreenController, WindowsHost};
use oreach_media_api::*;
use oreach_media_client::{MoonlightClient, NativeLibrary};
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use oreach_windows_media::{
    SurfaceRegistry, WindowsMediaLibrary, WindowsSinkFactory, WindowsSinkOptions,
};
use std::{
    num::NonZeroU64,
    sync::{Arc, Mutex, Weak},
    time::{Duration, Instant},
};

enum VirtualDisplayOwner {
    Starting(u64, VirtualDisplayPackage),
    Active(u64, Arc<VirtualDisplayLease>),
}

struct WindowsSuperScreen(Weak<WindowsAssembly>);

impl WindowsSuperScreen {
    fn owner(&self, lease: &SessionLease) -> Result<(Arc<WindowsAssembly>, u64), EngineError> {
        let denied = || error(MediaErrorCode::Unauthorized, "超级屏要求当前账号设备会话");
        let assembly = self.0.upgrade().ok_or_else(denied)?;
        let job = assembly.job.lock().unwrap().clone().ok_or_else(denied)?;
        if !job
            .control
            .as_ref()
            .is_some_and(|binding| binding.tailnet.is_none())
        {
            return Err(denied());
        }
        let view = job.view.lock().unwrap();
        let descriptor = lease.descriptor();
        if view.role != super::PlatformMediaRole::Host
            || view.generation != descriptor.generation.0.get()
            || view.session_id.as_deref() != Some(descriptor.id.as_str())
            || view.peer_device_id.as_deref() != Some(descriptor.peer_device_id.as_str())
        {
            return Err(denied());
        }
        Ok((assembly, view.authorization_id))
    }

    fn media_error(value: EngineError) -> MediaError {
        let EngineError::Failure { code, detail } = value;
        MediaError {
            code: serde_json::from_value(serde_json::Value::String(code))
                .unwrap_or(MediaErrorCode::CaptureUnavailable),
            stage: MediaStage::HostPrepare,
            detail,
            retryable: false,
            upstream_code: None,
        }
    }
}

impl SuperScreenController for WindowsSuperScreen {
    fn available(&self, lease: &SessionLease) -> bool {
        lease.validate().is_ok()
            && self
                .owner(lease)
                .is_ok_and(|(assembly, _)| assembly.super_screen_available())
    }

    fn enter(&self, lease: &SessionLease, operation: &OperationContext) -> MediaResult<String> {
        lease.validate()?;
        let (assembly, id) = self.owner(lease).map_err(Self::media_error)?;
        assembly
            .start_display_mode(id, 1280, 720, 30, true, Some(operation))
            .map_err(Self::media_error)
    }

    fn active(&self, lease: &SessionLease, display_id: &str) -> bool {
        self.owner(lease).is_ok_and(|(assembly, id)| {
            let owner = assembly.virtual_display.lock().unwrap();
            matches!(owner.as_ref(), Some(VirtualDisplayOwner::Active(owner, lease))
                if *owner == id && lease.is_super_screen()
                    && lease.active_display_id().is_ok_and(|actual| actual == display_id))
        })
    }

    fn exit(&self, lease: &SessionLease) -> MediaResult<()> {
        let (assembly, id) = self.owner(lease).map_err(Self::media_error)?;
        assembly.stop_virtual_display(id).map_err(Self::media_error)
    }
}
pub(crate) struct WindowsAssembly {
    pub(super) manager: MediaManager,
    paths: Paths,
    pub(super) base: MediaAdapters,
    pub(super) streams: StreamAdaptersV2,
    pub(super) routes: Arc<RouteSlot>,
    pub(super) job: Mutex<Option<Arc<Job>>>,
    pub(super) closing: std::sync::atomic::AtomicBool,
    pub(super) cleanup: Mutex<()>,
    pub(super) secrets: Arc<super::control_plane::windows::ScopedSecrets>,
    sink_factory: Arc<WindowsSinkFactory>,
    virtual_display: Mutex<Option<VirtualDisplayOwner>>,
    super_screen_prepared: std::sync::atomic::AtomicBool,
}
impl WindowsAssembly {
    pub fn new(
        manager: MediaManager,
        token: u64,
        root: String,
        data: String,
        engine: String,
        secrets: Box<dyn PlatformMediaSecrets>,
    ) -> Result<Arc<Self>, EngineError> {
        let paths = Paths::new(root, data, engine)?;
        // 诊断版默认记录底层退出路径；目录失败不能阻止正常使用。
        let _ = session_log::configure(&paths.data.join("diagnostics"));
        session_log::record(
            "engine",
            "windows.configured",
            &format!(
                "build={}",
                option_env!("OREACH_DIAGNOSTIC_BUILD").unwrap_or("development")
            ),
            true,
        );
        let routes = Arc::new(RouteSlot::default());
        let factory = Arc::new(unsafe {
            WindowsSinkFactory {
                library: WindowsMediaLibrary::load(&paths.sinks)?,
                registry: SurfaceRegistry::load(
                    &paths.engine,
                    PlatformToken(
                        NonZeroU64::new(token)
                            .ok_or_else(|| error(MediaErrorCode::Unauthorized, "平台令牌无效"))?,
                    ),
                )?,
                options: WindowsSinkOptions {
                    prefer_d3d11va: true,
                    native_input: false,
                    initial_audio_volume: 0,
                },
                input: None,
            }
        });
        let secrets = super::control_plane::windows::ScopedSecrets::new(secrets);
        let client = Arc::new(MoonlightClient::new(
            unsafe { NativeLibrary::load(&paths.client)? },
            manager.pairing_control(),
            Arc::new(Store(Box::new(secrets.clone()))),
            factory.clone(),
        ));
        let host = Arc::new(WindowsHost::new(
            HostPaths::new(&paths.root, &paths.data)?,
            routes.clone(),
        )?);
        let binding = host.clone();
        let completion = host.clone();
        let base = MediaAdapters {
            host: Some(host.clone()),
            client: Some(client.clone()),
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(move |context, route| binding.bind_route(context, route)),
                pairing_completed: Arc::new(move |lease, message| {
                    let host = completion.clone();
                    Box::pin(async move { host.pairing_completed(lease, message).await })
                }),
            })),
            host_base_port: Some(47989),
            ..MediaAdapters::default()
        };
        let streams = StreamAdaptersV2 {
            host: Some(host.clone()),
            client: Some(client),
            observation: Some(factory.clone()),
            ..StreamAdaptersV2::default()
        };
        manager.configure(base.clone())?;
        manager.configure_stream_v2(streams.clone())?;
        let assembly = Arc::new(Self {
            manager,
            paths,
            base,
            streams,
            routes,
            job: Mutex::new(None),
            closing: Default::default(),
            cleanup: Mutex::new(()),
            secrets,
            sink_factory: factory,
            virtual_display: Mutex::new(None),
            super_screen_prepared: Default::default(),
        });
        host.set_super_screen_controller(Arc::new(WindowsSuperScreen(Arc::downgrade(&assembly))));
        Ok(assembly)
    }
    pub(super) fn set_client_volume(
        &self,
        authorization_id: u64,
        media_id: u64,
        generation: u64,
        percent: i32,
    ) -> Result<(), EngineError> {
        if !(0..=100).contains(&percent) {
            return Err(error(
                MediaErrorCode::InvalidInput,
                "音量必须在 0 到 100 之间",
            ));
        }
        let job = self.current(authorization_id)?;
        job.check()?;
        if job.view.lock().unwrap().role != super::PlatformMediaRole::Client {
            return Err(error(
                MediaErrorCode::Unsupported,
                "只有控制端可以调整本机播放音量",
            ));
        }
        let started = job
            .start
            .try_lock()
            .map_err(|_| error(MediaErrorCode::Busy, "媒体正在交接，暂时不能调整音量"))?;
        let accepted = started
            .as_ref()
            .ok_or_else(|| error(MediaErrorCode::InvalidState, "媒体尚未启动"))?;
        if accepted.media_id.0.get() != media_id || accepted.generation.0.get() != generation {
            return Err(error(
                MediaErrorCode::StaleHandle,
                "音量请求不属于当前媒体世代",
            ));
        }
        self.sink_factory
            .set_volume(media_id, generation, percent as u32)
            .map_err(Into::into)
    }
    pub(super) fn start_virtual_display(
        &self,
        authorization_id: u64,
        width: u32,
        height: u32,
        hz: u32,
    ) -> Result<String, EngineError> {
        self.start_display_mode(authorization_id, width, height, hz, false, None)
    }

    pub(super) fn super_screen_available(&self) -> bool {
        self.super_screen_prepared
            .load(std::sync::atomic::Ordering::Acquire)
            && VirtualDisplayPackage::new(&self.paths.root, &self.paths.data)
                .is_ok_and(|package| package.driver_is_ready())
    }

    pub(super) fn prepare_super_screen(&self) -> Result<bool, EngineError> {
        use std::sync::atomic::Ordering;
        let _cleanup = self.cleanup.lock().unwrap();
        if self.super_screen_available() {
            return Ok(true);
        }
        if self.job.lock().unwrap().is_some() {
            return Ok(false);
        }
        let package = VirtualDisplayPackage::new(&self.paths.root, &self.paths.data)?;
        if !package.driver_is_ready() {
            return Ok(false);
        }
        package.verify_driver()?;
        package.recover()?;
        self.super_screen_prepared.store(true, Ordering::Release);
        Ok(true)
    }

    pub(super) fn start_headless_super_screen(
        &self,
        authorization_id: u64,
    ) -> Result<String, EngineError> {
        if oreach_host_windows::enumerate_displays().is_ok() {
            return Err(error(
                MediaErrorCode::InvalidState,
                "本机已有活动输出，请在远控显示页切换超级屏",
            ));
        }
        self.start_display_mode(authorization_id, 1280, 720, 30, true, None)
    }
    fn start_display_mode(
        &self,
        authorization_id: u64,
        width: u32,
        height: u32,
        hz: u32,
        super_screen: bool,
        display_change: Option<&OperationContext>,
    ) -> Result<String, EngineError> {
        let job = self.current(authorization_id)?;
        let check = || {
            if display_change.is_some_and(|op| op.cancellation.is_cancelled()) {
                return Err(error(MediaErrorCode::Cancelled, "超级屏切换已取消"));
            }
            job.check()
        };
        check()?;
        let view = job.view.lock().unwrap().clone();
        if super_screen
            && !job
                .control
                .as_ref()
                .is_some_and(|binding| binding.tailnet.is_none())
        {
            return Err(error(
                MediaErrorCode::Unauthorized,
                "超级屏只允许通过已认证的账号设备连接创建",
            ));
        }
        if view.role != super::PlatformMediaRole::Host
            || view.phase != super::MediaAuthorizationPhase::Ready
        {
            return Err(error(
                MediaErrorCode::InvalidState,
                "只有已就绪的本机共享授权可以创建副屏",
            ));
        }
        let started = job
            .start
            .try_lock()
            .map_err(|_| error(MediaErrorCode::Busy, "媒体正在启动或停止"))?;
        if started.is_some() != display_change.is_some() {
            return Err(error(
                MediaErrorCode::Busy,
                "当前媒体状态不允许启动虚拟显示器",
            ));
        }
        let package = VirtualDisplayPackage::new(&self.paths.root, &self.paths.data)?;
        if super_screen
            && (!self
                .super_screen_prepared
                .load(std::sync::atomic::Ordering::Acquire)
                || !package.driver_is_ready())
        {
            return Err(error(
                MediaErrorCode::PermissionRequired,
                "当前被控端的超级屏未在安装和启动时完成准备",
            ));
        }
        {
            let mut slot = self.virtual_display.lock().unwrap();
            match slot.as_ref() {
                Some(VirtualDisplayOwner::Active(owner, lease))
                    if *owner == authorization_id && lease.is_super_screen() == super_screen =>
                {
                    return lease.active_display_id();
                }
                Some(VirtualDisplayOwner::Active(_, _))
                | Some(VirtualDisplayOwner::Starting(_, _)) => {
                    return Err(error(
                        MediaErrorCode::Busy,
                        "另一授权正在创建或恢复虚拟副屏",
                    ));
                }
                None => {
                    *slot = Some(VirtualDisplayOwner::Starting(
                        authorization_id,
                        package.clone(),
                    ))
                }
            }
        }
        if let Err(error_value) = package.verify_driver() {
            self.clear_virtual_display_start(authorization_id);
            return Err(error_value);
        }
        package.recover()?;
        if let Err(error_value) = check() {
            if package.recover().is_ok() {
                self.clear_virtual_display_start(authorization_id);
            }
            return Err(error_value);
        }
        let lease = match if super_screen {
            package.start_super_screen(width, height, hz, check)
        } else {
            package.start_lease(width, height, hz, check)
        } {
            Ok(lease) => Arc::new(lease),
            Err(error_value) => {
                if package.recover().is_ok() {
                    self.clear_virtual_display_start(authorization_id);
                }
                return Err(error_value);
            }
        };
        {
            let mut slot = self.virtual_display.lock().unwrap();
            if !matches!(slot.as_ref(), Some(VirtualDisplayOwner::Starting(owner, _)) if *owner == authorization_id)
            {
                return Err(error(
                    MediaErrorCode::Busy,
                    "副屏创建状态已变化；恢复 owner 保持占用",
                ));
            }
            *slot = Some(VirtualDisplayOwner::Active(authorization_id, lease.clone()));
        }
        let display_id = match lease.active_display_id() {
            Ok(display_id) => display_id,
            Err(error_value) => {
                let _ = lease.stop_and_restore();
                return Err(error_value);
            }
        };
        if let Err(error_value) = check() {
            lease.interrupt();
            let _ = lease.stop_and_restore();
            return Err(error_value);
        }
        oreach_host_windows::set_virtual_display_id(Some(display_id.clone()));
        Ok(display_id)
    }
    fn clear_virtual_display_start(&self, authorization_id: u64) {
        let mut slot = self.virtual_display.lock().unwrap();
        if matches!(slot.as_ref(), Some(VirtualDisplayOwner::Starting(owner, _)) if *owner == authorization_id)
        {
            *slot = None;
        }
    }
    pub(super) fn validate_host_display(
        &self,
        authorization_id: u64,
        display_id: &str,
    ) -> Result<(), EngineError> {
        let slot = self.virtual_display.lock().unwrap();
        match slot.as_ref() {
            Some(VirtualDisplayOwner::Starting(owner, _)) if *owner == authorization_id => {
                return Err(error(MediaErrorCode::Busy, "副屏 helper 正在启动"))
            }
            Some(VirtualDisplayOwner::Starting(_, _)) => {
                return Err(error(MediaErrorCode::Busy, "副屏 helper 由另一授权启动"))
            }
            Some(VirtualDisplayOwner::Active(owner, lease)) => {
                if *owner != authorization_id {
                    return Err(error(MediaErrorCode::Busy, "副屏由另一授权持有"));
                }
                if lease.active_display_id()? != display_id {
                    return Err(error(
                        MediaErrorCode::Unauthorized,
                        "host display_id 必须匹配当前 helper lease 返回的真实 GDI 输出",
                    ));
                }
            }
            None => (),
        }
        Ok(())
    }
    pub(super) fn interrupt_virtual_display(&self, authorization_id: u64) {
        // 活跃 host 仍在使用输出时，必须先停 Sunshine 和路由，再由 stop_virtual_display 恢复拓扑。
        let Ok(job) = self.current(authorization_id) else {
            return;
        };
        let Ok(started) = job.start.try_lock() else {
            return;
        };
        if started.is_some() {
            return;
        }
        drop(started);

        if let Some(VirtualDisplayOwner::Active(owner, lease)) =
            self.virtual_display.lock().unwrap().as_ref()
        {
            if *owner == authorization_id {
                lease.interrupt();
            }
        }
    }
    pub(super) fn stop_virtual_display(&self, authorization_id: u64) -> Result<(), EngineError> {
        let (lease, starting_package) = {
            let slot = self.virtual_display.lock().unwrap();
            match slot.as_ref() {
                Some(VirtualDisplayOwner::Active(owner, lease)) if *owner == authorization_id => {
                    (Some(lease.clone()), None)
                }
                Some(VirtualDisplayOwner::Starting(owner, package))
                    if *owner == authorization_id =>
                {
                    (None, Some(package.clone()))
                }
                Some(VirtualDisplayOwner::Starting(_, _)) => {
                    return Err(error(
                        MediaErrorCode::Busy,
                        "副屏 helper 尚在启动，保留恢复 owner",
                    ))
                }
                Some(_) => return Err(error(MediaErrorCode::Busy, "副屏恢复 owner 与授权不匹配")),
                None => (None, None),
            }
        };
        if let Some(package) = starting_package {
            package.recover()?;
            let mut slot = self.virtual_display.lock().unwrap();
            if matches!(slot.as_ref(), Some(VirtualDisplayOwner::Starting(owner, _)) if *owner == authorization_id)
            {
                *slot = None;
            }
            return Ok(());
        }
        if let Some(lease) = lease {
            lease.stop_and_restore()?;
            oreach_host_windows::set_virtual_display_id(None);
            let mut slot = self.virtual_display.lock().unwrap();
            if slot.as_ref().is_some_and(|current| matches!(current, VirtualDisplayOwner::Active(owner, current) if *owner == authorization_id && Arc::ptr_eq(current, &lease))) {
                *slot = None;
            }
        }
        Ok(())
    }
    pub(super) fn install_virtual_display_driver(
        &self,
        confirmed: bool,
    ) -> Result<(), EngineError> {
        if self.virtual_display.lock().unwrap().is_some() {
            return Err(error(
                MediaErrorCode::Busy,
                "副屏正在使用，停止并恢复拓扑后才能管理驱动",
            ));
        }
        VirtualDisplayPackage::new(&self.paths.root, &self.paths.data)?.install_driver(confirmed)
    }
    pub(super) fn uninstall_virtual_display_driver(
        &self,
        confirmed: bool,
    ) -> Result<(), EngineError> {
        if self.virtual_display.lock().unwrap().is_some() {
            return Err(error(
                MediaErrorCode::Busy,
                "副屏正在使用，停止并恢复拓扑后才能管理驱动",
            ));
        }
        VirtualDisplayPackage::new(&self.paths.root, &self.paths.data)?.uninstall_driver(confirmed)
    }
    pub(super) fn install(&self, transport: RouteTransport, job: &Job) -> Result<u32, EngineError> {
        transport.lease.validate()?;

        // 固定上游完整音频上界1320（含CBC/RTP/FEC）、双向ENet上界900；外层封套另计。
        let requirements = DatagramRequirements {
            video_overhead: 64,
            max_audio_payload: 1320,
            max_control_payload: 900,
            requested_video_packet_size: 1024,
        };
        let profile = transport.media_control_profile();
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            job.check()?;
            let size = transport
                .session
                .max_datagram_size()
                .map_err(|_| error(MediaErrorCode::TransportClosed, "媒体传输已经关闭"))?;
            match requirements.negotiate_for(size, profile) {
                Ok(_) => break,
                Err(e) if Instant::now() >= deadline => return Err(e.into()),
                Err(_) => std::thread::sleep(Duration::from_millis(20)),
            }
        }
        // client的唯一acceptor由真实offer控制读者交还；禁止调用会抢读者的new_quic。
        let incoming = transport.incoming.take(Duration::from_secs(60), job)?;
        job.check()?;
        let stream = crate::media_stream::route_config(&self.manager, profile);
        let proxy = Arc::new(GameStreamProxy::new_quic_readers_with_stream_control(
            transport.session,
            transport.lease,
            requirements,
            incoming,
            transport.datagrams,
            stream,
        )?);
        self.install_proxy(proxy, RouteKind::Quic, job)
    }
    pub(super) fn install_tailnet(&self, job: &Job) -> Result<u32, EngineError> {
        job.check()?;
        let owner = job
            .control
            .as_ref()
            .and_then(|c| c.tailnet.as_ref())
            .ok_or_else(|| error(MediaErrorCode::Unauthorized, "缺少Tailnet owner"))?
            .owner()?;
        let stream =
            crate::media_stream::route_config(&self.manager, owner.media_control_profile());
        let proxy = Arc::new(GameStreamProxy::new_tailnet_with_stream_control(
            owner.binding()?,
            owner.lease(),
            DatagramRequirements {
                video_overhead: 64,
                max_audio_payload: 1320,
                max_control_payload: 900,
                requested_video_packet_size: 1024,
            },
            stream,
        )?);
        self.install_proxy(proxy, RouteKind::Tailnet, job)
    }
    fn install_proxy(
        &self,
        proxy: Arc<GameStreamProxy>,
        kind: RouteKind,
        job: &Job,
    ) -> Result<u32, EngineError> {
        let packet = proxy.mtu_plan().video_packet_size;
        *self.routes.0.lock().unwrap() = Some(proxy.clone());
        let mut adapters = self.base.clone();
        let mut streams = self.streams.clone();
        if let Some(tailnet) = job.control.as_ref().and_then(|c| c.tailnet.as_ref()) {
            let host = Arc::new(WindowsHost::new(
                HostPaths::new(&self.paths.root, &self.paths.data.join(tailnet.namespace()))?,
                self.routes.clone(),
            )?);
            let binding = host.clone();
            let completion = host.clone();
            adapters.host = Some(host.clone());
            streams.host = Some(host);
            adapters.host_hooks = Some(Arc::new(HostHooks {
                bind_route: Arc::new(move |context, route| binding.bind_route(context, route)),
                pairing_completed: Arc::new(move |lease, message| {
                    let host = completion.clone();
                    Box::pin(async move { host.pairing_completed(lease, message).await })
                }),
            }));
        }
        adapters.route = Some(proxy.clone());
        adapters.route_kinds = vec![kind];
        let closing = proxy.clone();
        adapters.close_transport = Some(Arc::new(move || {
            let proxy = closing.clone();
            Box::pin(async move { proxy.shutdown().await })
        }));
        self.manager.configure(adapters)?;
        crate::media_stream::install(&self.manager, proxy, streams)?;
        job.check()?;
        Ok(packet)
    }
}
