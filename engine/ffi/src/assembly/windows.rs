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
use oreach_host_windows::{HostPaths, WindowsHost};
use oreach_media_api::*;
use oreach_media_client::{MoonlightClient, NativeLibrary};
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use oreach_windows_media::{
    SurfaceRegistry, WindowsMediaLibrary, WindowsSinkFactory, WindowsSinkOptions,
};
use std::{
    num::NonZeroU64,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

enum VirtualDisplayOwner {
    Starting(u64, VirtualDisplayPackage),
    Active(u64, Arc<VirtualDisplayLease>),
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
            host: Some(host),
            client: Some(client),
            observation: Some(factory.clone()),
            ..StreamAdaptersV2::default()
        };
        manager.configure(base.clone())?;
        manager.configure_stream_v2(streams.clone())?;
        Ok(Arc::new(Self {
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
        }))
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
        let job = self.current(authorization_id)?;
        job.check()?;
        let view = job.view.lock().unwrap().clone();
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
        if started.is_some() {
            return Err(error(MediaErrorCode::Busy, "host 媒体已经启动"));
        }
        let package = VirtualDisplayPackage::new(&self.paths.root, &self.paths.data)?;
        {
            let mut slot = self.virtual_display.lock().unwrap();
            match slot.as_ref() {
                Some(VirtualDisplayOwner::Active(owner, lease)) if *owner == authorization_id => {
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
        if let Err(error_value) = job.check() {
            if package.recover().is_ok() {
                self.clear_virtual_display_start(authorization_id);
            }
            return Err(error_value);
        }
        let lease = match package.start_lease(width, height, hz, || job.check()) {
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
        if let Err(error_value) = job.check() {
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
