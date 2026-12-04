// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, host::Host, job::Job, runtime::AndroidAssembly};
use crate::{assembly::PlatformMediaRole as Role, EngineError};
use oreach_core::media::{HostHooks, RouteTransport};
use oreach_host_android::AndroidHostBackend;
use oreach_media_api::*;
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use std::{
    num::NonZeroU64,
    sync::Arc,
    time::{Duration, Instant},
};

impl AndroidAssembly {
    pub(super) fn install(
        &self,
        transport: Option<RouteTransport>,
        job: &Job,
    ) -> Result<u32, EngineError> {
        job.check()?;
        if job.binding.expected.role == Role::Client {
            let deadline = Instant::now() + Duration::from_secs(60);
            loop {
                job.check()?;
                match self.manager.received_offer() {
                    Ok(offer) => {
                        offer.validate_for(job.lease.descriptor())?;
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
            max_audio_payload: 1320,
            max_control_payload: 900,
            requested_video_packet_size: 1024,
        };
        let Some(transport) = transport else {
            let owner = job
                .binding
                .tailnet
                .as_ref()
                .ok_or_else(|| error(MediaErrorCode::Unauthorized, "缺少Tailnet owner"))?
                .owner()?;
            let stream =
                crate::media_stream::route_config(&self.manager, owner.media_control_profile());
            let proxy = Arc::new(GameStreamProxy::new_tailnet_with_stream_control(
                owner.binding()?,
                job.lease.clone(),
                requirements,
                stream,
            )?);
            return self.install_proxy(proxy, RouteKind::Tailnet, job);
        };
        let profile = transport.media_control_profile();
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            job.check()?;
            let size = transport
                .session
                .max_datagram_size()
                .map_err(|_| error(MediaErrorCode::TransportClosed, "媒体传输已关闭"))?;
            match requirements.negotiate_for(size, profile) {
                Ok(_) => break,
                Err(e) if Instant::now() >= deadline => return Err(e.into()),
                Err(_) => job.pause(Duration::from_millis(20))?,
            }
        }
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
    fn install_proxy(
        &self,
        proxy: Arc<GameStreamProxy>,
        kind: RouteKind,
        job: &Job,
    ) -> Result<u32, EngineError> {
        let packet = proxy.mtu_plan().video_packet_size;
        *self.proxy.lock().unwrap() = Some(proxy.clone());
        let mut adapters = self.base.clone();
        let mut streams = self.streams.clone();
        if let Some(tailnet) = &job.binding.tailnet {
            let host = Arc::new(Host::new(
                AndroidHostBackend::new(
                    PlatformToken(NonZeroU64::new(self.platform.token()).unwrap()),
                    self.data.join(tailnet.namespace()).join("host"),
                )?,
                self.jobs.clone(),
            ));
            *self.tailnet_host.lock().unwrap() = Some(host.clone());
            let binding = host.clone();
            let completion = host.clone();
            adapters.host = Some(host.clone());
            streams.host = Some(host);
            adapters.host_hooks = Some(Arc::new(HostHooks {
                bind_route: Arc::new(move |context, route| binding.bind_route(context, route)),
                pairing_completed: Arc::new(move |lease, message| {
                    let host = completion.clone();
                    Box::pin(async move { host.completed(lease, message).await })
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
