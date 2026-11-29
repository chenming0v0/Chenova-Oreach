// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    authorization::Job, error, paths::Paths, route::RouteSlot, secrets::Store, PlatformMediaSecrets,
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

pub(crate) struct WindowsAssembly {
    pub(super) manager: MediaManager,
    paths: Paths,
    pub(super) base: MediaAdapters,
    pub(super) routes: Arc<RouteSlot>,
    pub(super) job: Mutex<Option<Arc<Job>>>,
    pub(super) closing: std::sync::atomic::AtomicBool,
    pub(super) cleanup: Mutex<()>,
    pub(super) secrets: Arc<super::control_plane::windows::ScopedSecrets>,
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
        let routes = Arc::new(RouteSlot::default());
        let factory = unsafe {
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
                    prefer_d3d11va: false,
                    native_input: false,
                },
                input: None,
            }
        };
        let secrets = super::control_plane::windows::ScopedSecrets::new(secrets);
        let client = Arc::new(MoonlightClient::new(
            unsafe { NativeLibrary::load(&paths.client)? },
            manager.pairing_control(),
            Arc::new(Store(Box::new(secrets.clone()))),
            Arc::new(factory),
        ));
        let host = Arc::new(WindowsHost::new(
            HostPaths::new(&paths.root, &paths.data)?,
            routes.clone(),
        )?);
        let binding = host.clone();
        let completion = host.clone();
        let base = MediaAdapters {
            host: Some(host),
            client: Some(client),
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
        manager.configure(base.clone())?;
        Ok(Arc::new(Self {
            manager,
            paths,
            base,
            routes,
            job: Mutex::new(None),
            closing: Default::default(),
            cleanup: Mutex::new(()),
            secrets,
        }))
    }
    pub(super) fn install(&self, transport: RouteTransport, job: &Job) -> Result<u32, EngineError> {
        transport.lease.validate()?;

        // 上游最大音频实测1320、ENet默认900；此处保守容纳1400配置，运行期继续拒绝超限包。
        let requirements = DatagramRequirements {
            video_overhead: 64,
            max_audio_payload: 1400,
            max_control_payload: 1400,
            requested_video_packet_size: 1024,
        };
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            job.check()?;
            let size = transport
                .session
                .max_datagram_size()
                .map_err(|_| error(MediaErrorCode::TransportClosed, "媒体传输已经关闭"))?;
            match requirements.negotiate(size) {
                Ok(_) => break,
                Err(e) if Instant::now() >= deadline => return Err(e.into()),
                Err(_) => std::thread::sleep(Duration::from_millis(20)),
            }
        }
        // client的唯一acceptor由真实offer控制读者交还；禁止调用会抢读者的new_quic。
        let incoming = transport.incoming.take(Duration::from_secs(60), job)?;
        job.check()?;
        let proxy = Arc::new(GameStreamProxy::new_quic_readers(
            transport.session,
            transport.lease,
            requirements,
            incoming,
            transport.datagrams,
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
        let proxy = Arc::new(GameStreamProxy::new_tailnet(
            owner.binding()?,
            owner.lease(),
            DatagramRequirements {
                video_overhead: 64,
                max_audio_payload: 1400,
                max_control_payload: 1400,
                requested_video_packet_size: 1024,
            },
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
        if let Some(tailnet) = job.control.as_ref().and_then(|c| c.tailnet.as_ref()) {
            let host = Arc::new(WindowsHost::new(
                HostPaths::new(&self.paths.root, &self.paths.data.join(tailnet.namespace()))?,
                self.routes.clone(),
            )?);
            let binding = host.clone();
            let completion = host.clone();
            adapters.host = Some(host);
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
        adapters.close_transport = Some(Arc::new(move || {
            let proxy = proxy.clone();
            Box::pin(async move { proxy.shutdown().await })
        }));
        self.manager.configure(adapters)?;
        job.check()?;
        Ok(packet)
    }
}
