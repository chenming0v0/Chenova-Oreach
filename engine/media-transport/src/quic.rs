// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    error::ornova_error,
    route::{Registry, RouteState},
    runtime::{lock, Jobs, Stop, POLL},
    tcp_proxy,
};
use oreach_media_api::{MediaErrorCode as Code, MediaResult, MediaRole, StreamControlProfile};
use ornova::{MediaAcceptor, MediaDatagrams, MediaSession};
use std::sync::{Arc, Mutex, Weak};

pub(crate) struct Quic {
    pub session: MediaSession,
    stop: Arc<Stop>,
    jobs: Jobs,
    closing: Mutex<()>,
}
impl Quic {
    pub fn from_owned_session(session: MediaSession) -> Self {
        Self {
            session,
            stop: Arc::new(Stop::default()),
            jobs: Jobs::default(),
            closing: Mutex::new(()),
        }
    }

    pub fn new(session: MediaSession) -> MediaResult<(Self, MediaAcceptor, MediaDatagrams)> {
        let accept = session.take_acceptor().map_err(ornova_error)?;
        let packets = session.take_datagrams().map_err(ornova_error)?;
        Ok((
            Self {
                session,
                stop: Arc::new(Stop::default()),
                jobs: Jobs::default(),
                closing: Mutex::new(()),
            },
            accept,
            packets,
        ))
    }
    pub fn start(
        &self,
        mut accept: MediaAcceptor,
        mut packets: MediaDatagrams,
        registry: Weak<Registry>,
        profile: StreamControlProfile,
    ) -> MediaResult<()> {
        let stop = self.stop.clone();
        let routes = registry.clone();
        self.jobs.spawn(&self.stop, move || {
            while !stop.is_set() {
                match packets.read_datagram(POLL) {
                    Ok(bytes) => {
                        if let Ok(packet) = control::decode_packet(&bytes) {
                            if let Some(route) = routes.upgrade().and_then(|r| r.find(packet.id)) {
                                if let Some(epoch) =
                                    route.epoch_for(packet.profile, packet.revision)
                                {
                                    route.incoming(&epoch, packet.channel, packet.payload);
                                }
                            }
                        }
                    }
                    Err(ornova::Error::Timeout) => {}
                    Err(err) => {
                        fail_all(&routes, ornova_error(err));
                        break;
                    }
                }
            }
        })?;
        let stop = self.stop.clone();
        self.jobs.spawn(&self.stop, move || {
            // Ornova 自身有16条流上限；头解析并行，避免慢头阻塞后续合法流。
            let headers = Jobs::default();
            while !stop.is_set() {
                match accept.accept_bi(POLL) {
                    Ok(mut stream) => {
                        let routes = registry.clone();
                        let cancel = stream.cancel_handle();
                        let hook = stop.hook(move || cancel.cancel());
                        let worker_stop = stop.clone();
                        let result = headers.spawn(&stop, move || {
                            let _hook = hook;
                            let parsed = control::read_header_for(profile, || {
                                if worker_stop.is_set() {
                                    return Err(crate::error::error(
                                        Code::Cancelled,
                                        "分发器已取消",
                                    ));
                                }
                                stream.read(POLL).map_err(ornova_error)
                            });
                            if let Ok((header, pending)) = parsed {
                                if let Some(route) = routes
                                    .upgrade()
                                    .and_then(|r| r.find(header.header.media_id))
                                {
                                    if route.role == MediaRole::Host
                                        && header
                                            .header
                                            .validate_for(&route.descriptor.context)
                                            .is_ok()
                                        && route.check().is_ok()
                                    {
                                        if let Some(epoch) =
                                            route.epoch_for(profile, header.revision)
                                        {
                                            tcp_proxy::accept_quic(
                                                route,
                                                epoch,
                                                header.header.channel,
                                                stream,
                                                pending,
                                            );
                                        }
                                    }
                                }
                            }
                        });
                        if result.is_err() {
                            break;
                        }
                    }
                    Err(ornova::Error::Timeout) => {}
                    Err(err) => {
                        fail_all(&registry, ornova_error(err));
                        break;
                    }
                }
            }
            let _ = headers.join();
        })
    }
    pub fn shutdown(&self) -> MediaResult<()> {
        self.stop.cancel();
        let _closing = lock(&self.closing);
        self.jobs.join()
    }
}
fn fail_all(registry: &Weak<Registry>, error: oreach_media_api::MediaError) {
    if let Some(registry) = registry.upgrade() {
        for route in registry.routes() {
            RouteState::fail(&route, error.clone());
        }
    }
}
impl Drop for Quic {
    fn drop(&mut self) {
        self.stop.cancel();
    }
}
