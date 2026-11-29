// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    binding::Binding, error, host::Host, job::Job, secrets::Secrets, AndroidMediaRouteBinding,
};
use crate::{
    assembly::{MediaAuthorizationPhase as Phase, PlatformMediaRole as Role, PlatformMediaSecrets},
    platform::PlatformRegistry,
    Engine, EngineError,
};
use oreach_android_media::{
    AndroidMediaLibrary, AndroidSinkFactory, AndroidSinkOptions, SurfaceRegistry,
};
use oreach_core::media::{HostHooks, MediaAdapters, MediaManager, RouteTransport};
use oreach_host_android::AndroidHostBackend;
use oreach_media_api::*;
use oreach_media_client::{MoonlightClient, NativeLibrary};
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use std::{
    num::NonZeroU64,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};

pub(crate) struct AndroidAssembly {
    pub(super) manager: MediaManager,
    pub(super) platform: Arc<PlatformRegistry>,
    pub(super) base: MediaAdapters,
    pub(super) host: Arc<Host>,
    pub(super) jobs: Arc<Mutex<Option<Arc<Job>>>>,
    pub(super) proxy: Mutex<Option<Arc<GameStreamProxy>>>,
    pub(super) cleanup: Mutex<()>,
    pub(super) closing: AtomicBool,
    pub(super) secrets: Arc<Secrets>,
}
impl AndroidAssembly {
    pub fn new(
        manager: MediaManager,
        platform: Arc<PlatformRegistry>,
        native: String,
        data: String,
        secrets: Box<dyn PlatformMediaSecrets>,
    ) -> Result<Arc<Self>, EngineError> {
        let native = PathBuf::from(native);
        let data = PathBuf::from(data);
        if !native.is_absolute() || !data.is_absolute() {
            return Err(error(
                MediaErrorCode::InvalidInput,
                "Android媒体路径必须来自应用绝对路径",
            ));
        }
        // 保留ClassLoader的APK!/lib路径，dlopen重用已加载的同一DSO。
        let factory = unsafe {
            AndroidSinkFactory {
                library: AndroidMediaLibrary::load(&native.join("liboreach_android_media.so"))?,
                registry: SurfaceRegistry::new(
                    platform.token(),
                    crate::platform::oreach_media_acquire_surface_v1,
                    crate::platform::oreach_media_release_platform_pin_v1,
                )?,
                options: AndroidSinkOptions::default(),
            }
        };
        let secrets = Secrets::new(secrets);
        let client = Arc::new(MoonlightClient::new(
            unsafe { NativeLibrary::load(&native.join("liboreach_media_client.so"))? },
            manager.pairing_control(),
            secrets.clone(),
            Arc::new(factory),
        ));
        let jobs = Arc::new(Mutex::new(None));
        let host = Arc::new(Host::new(
            AndroidHostBackend::new(
                PlatformToken(NonZeroU64::new(platform.token()).unwrap()),
                data.join("host"),
            )?,
            jobs.clone(),
        ));
        let binding = host.clone();
        let completion = host.clone();
        let base = MediaAdapters {
            host: Some(host.clone()),
            client: Some(client),
            host_base_port: Some(47989),
            host_hooks: Some(Arc::new(HostHooks {
                bind_route: Arc::new(move |context, route| binding.bind_route(context, route)),
                pairing_completed: Arc::new(move |lease, message| {
                    let host = completion.clone();
                    Box::pin(async move { host.completed(lease, message).await })
                }),
            })),
            ..MediaAdapters::default()
        };
        manager.configure(base.clone())?;
        Ok(Arc::new(Self {
            manager,
            platform,
            base,
            host,
            jobs,
            secrets,
            proxy: Mutex::new(None),
            cleanup: Mutex::new(()),
            closing: AtomicBool::new(false),
        }))
    }
    pub(super) fn current(&self, id: u64) -> Result<Arc<Job>, EngineError> {
        self.jobs
            .lock()
            .unwrap()
            .as_ref()
            .filter(|j| j.view.lock().unwrap().authorization_id == id)
            .cloned()
            .ok_or_else(|| error(MediaErrorCode::StaleHandle, "Android媒体授权编号已失效"))
    }
    pub(super) fn begin(
        self: &Arc<Self>,
        engine: &Engine,
        expected: AndroidMediaRouteBinding,
    ) -> Result<u64, EngineError> {
        let _cleanup = self
            .cleanup
            .try_lock()
            .map_err(|_| error(MediaErrorCode::Busy, "Android媒体正在回收"))?;
        if self.closing.load(Ordering::Acquire) {
            return Err(error(
                MediaErrorCode::InvalidState,
                "Android媒体入口正在关闭",
            ));
        }
        let mut slot = self.jobs.lock().unwrap();
        if slot
            .as_ref()
            .is_some_and(|j| !j.released.load(Ordering::Acquire))
        {
            return Err(error(
                MediaErrorCode::Busy,
                "请先完整回收当前Android媒体会话",
            ));
        }
        let binding = Binding::read(engine, expected)?;
        self.manager.configure(self.base.clone())?;
        static NEXT: AtomicU64 = AtomicU64::new(1);
        let id = NEXT
            .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |v| v.checked_add(1))
            .map_err(|_| error(MediaErrorCode::Busy, "授权编号耗尽"))?;
        let transport = engine.take_media_transport(&binding.expected.route_id)?;
        let job = Job::new(
            id,
            binding,
            transport.lease.clone(),
            transport.session.cancel_handle(),
        );
        // 领取后立即保留所有者，失败也由release撤销/join；绝不重复authorize。
        *slot = Some(job.clone());
        self.secrets.bind(Some(&job.binding.expected.profile_id));
        let running = job.clone();
        let assembly = self.clone();
        let worker = std::thread::Builder::new()
            .name("oreach-android-route".into())
            .spawn(move || {
                let result = assembly.install(transport, &running);
                let mut view = running.view.lock().unwrap();
                match result {
                    Ok(packet) if running.check().is_ok() => {
                        view.packet_size = packet;
                        view.phase = Phase::Ready;
                    }
                    result => {
                        view.phase = Phase::Failed;
                        view.failure = Some(match result {
                            Err(EngineError::Failure { detail, .. }) => detail,
                            _ => "媒体授权已经撤销".into(),
                        });
                        drop(view);
                        running.cancel();
                        assembly
                            .manager
                            .revoke_session(&running.binding.expected.session_id);
                    }
                }
            });
        match worker {
            Ok(worker) => *job.worker.lock().unwrap() = Some(worker),
            Err(_) => {
                job.cancel();
                self.manager
                    .revoke_session(&job.binding.expected.session_id);
                let mut view = job.view.lock().unwrap();
                view.phase = Phase::Failed;
                view.failure = Some("无法创建Android媒体线程".into());
            }
        }
        Ok(id)
    }
    fn install(&self, transport: RouteTransport, job: &Job) -> Result<u32, EngineError> {
        job.check()?;
        if job.binding.expected.role == Role::Client {
            let deadline = Instant::now() + Duration::from_secs(60);
            loop {
                job.check()?;
                match self.manager.received_offer() {
                    Ok(offer) => {
                        offer.validate_for(transport.lease.descriptor())?;
                        break;
                    }
                    Err(e)
                        if e.code == MediaErrorCode::InvalidState && Instant::now() < deadline =>
                    {
                        job.pause(Duration::from_millis(20))?
                    }
                    Err(e) => return Err(e.into()),
                }
            }
        }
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
                .map_err(|_| error(MediaErrorCode::TransportClosed, "媒体传输已关闭"))?;
            match requirements.negotiate(size) {
                Ok(_) => break,
                Err(e) if Instant::now() >= deadline => return Err(e.into()),
                Err(_) => job.pause(Duration::from_millis(20))?,
            }
        }
        let incoming = transport.incoming.take(Duration::from_secs(60), job)?;
        job.check()?;
        let proxy = Arc::new(GameStreamProxy::new_quic_readers(
            transport.session,
            transport.lease,
            requirements,
            incoming,
            transport.datagrams,
        )?);
        let packet = proxy.mtu_plan().video_packet_size;
        *self.proxy.lock().unwrap() = Some(proxy.clone());
        let mut adapters = self.base.clone();
        adapters.route = Some(proxy.clone());
        adapters.route_kinds = vec![RouteKind::Quic];
        adapters.close_transport = Some(Arc::new(move || {
            let proxy = proxy.clone();
            Box::pin(async move { proxy.shutdown().await })
        }));
        self.manager.configure(adapters)?;
        job.check()?;
        Ok(packet)
    }
}
