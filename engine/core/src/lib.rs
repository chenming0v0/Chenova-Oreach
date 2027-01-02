// SPDX-License-Identifier: AGPL-3.0-only
mod assistance;
mod backend;
pub mod control_plane;
pub mod coordination;
mod devices;
mod diagnostic;
mod error;
mod lifecycle;
pub mod media;
mod media_connection;
mod routes;
mod session;
pub mod tailnet_media;
mod tailnet_reference;
mod trust;
mod tunnel;
pub use tailnet_reference::{TailnetPeerRef, TailnetPeerSnapshot};

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
pub use error::{Error, Result};
use oreach_mini_backend::{copy_identity, unix_seconds, MiniBackend};
use ornova::Identity;
use serde::de::DeserializeOwned;
use serde::Deserialize;
use serde_json::{json, Value};
use std::net::{IpAddr, SocketAddr, UdpSocket};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    mpsc, Arc, Mutex, MutexGuard,
};
use std::time::Duration;
use zeroize::Zeroizing;

pub struct Engine {
    identity: Identity,
    media_manager: Mutex<Option<media::MediaManager>>,
    media_transport: media::TransportSlot,
    worker: Mutex<Option<session::Worker>>,
    snapshot: session::Snapshot,
    closed: AtomicBool,
    control: Arc<control_plane::ControlPlane>,
    routes: routes::Routes,
    tunnel: tunnel::Tunnel,
    tailnet_media: Arc<tailnet_media::service::Service>,
    authenticated: control_plane::transport::ReferenceSlot,
    tunnel_socket: Mutex<Option<(String, oreach_tunnel::Socket)>>,
    connection_epoch: std::sync::atomic::AtomicU64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ListenInput {
    #[serde(default = "default_bind")]
    bind_addr: String,
    advertise_addr: Option<String>,
    expected_peer_public_key: Option<String>,
}
fn default_bind() -> String {
    "0.0.0.0:0".into()
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ConnectInput {
    #[serde(default)]
    requested_grant: control_plane::SessionGrant,
    #[serde(default)]
    user_confirmed: bool,
    invite: Option<String>,
    route_id: Option<String>,
    target_device_id: Option<String>,
    verification_code: Option<String>,
    bind_addr: Option<String>,
    advertise_addr: Option<String>,
    expected_peer_public_key: Option<String>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ProbeInput {
    message: String,
}

#[derive(Deserialize)]
struct OperationName {
    op: String,
}

fn parse<T: DeserializeOwned>(payload: &str) -> Result<T> {
    serde_json::from_str(payload).map_err(|_| Error::invalid("请求 JSON 或字段无效"))
}

fn empty(payload: &str) -> Result<()> {
    let object: serde_json::Map<String, Value> = parse(payload)?;
    if object.is_empty() {
        Ok(())
    } else {
        Err(Error::invalid("此操作只接受空对象"))
    }
}

impl Engine {
    pub fn new(identity_pkcs8: Option<String>) -> Result<Self> {
        let identity = match identity_pkcs8 {
            Some(pem) => {
                let pem = Zeroizing::new(pem);
                if pem.len() > 16384 {
                    return Err(Error::invalid("身份 PEM 过大"));
                }
                Identity::from_pkcs8_pem(&pem).map_err(oreach_mini_backend::failure)?
            }
            None => Identity::generate().map_err(|_| Error::io())?,
        };
        Ok(Self {
            identity,
            media_manager: Mutex::new(None),
            media_transport: Default::default(),
            worker: Mutex::new(None),
            snapshot: Arc::new(Mutex::new(json!({"status":"idle"}))),
            closed: AtomicBool::new(false),
            control: Default::default(),
            routes: Default::default(),
            tunnel: Default::default(),
            tailnet_media: Default::default(),
            authenticated: Arc::new(Mutex::new(None)),
            tunnel_socket: Mutex::new(None),
            connection_epoch: std::sync::atomic::AtomicU64::new(0),
        })
    }

    fn active(&self) -> Result<MutexGuard<'_, Option<session::Worker>>> {
        let guard = self.worker.lock().map_err(|_| Error::io())?;
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        Ok(guard)
    }

    fn stop(worker: &mut Option<session::Worker>) -> Result<()> {
        if let Some(active) = worker.as_ref() {
            active.cancel.store(true, Ordering::Release);
            active.transport_cancel.cancel();
            let deadline = std::time::Instant::now() + session::WORKER_STOP_TIMEOUT;
            while !active.join.is_finished() {
                if std::time::Instant::now() >= deadline {
                    // 保留尚未结束的所有者，下次切换必须先等它退出，避免迟到写入新会话。
                    return Err(Error::timeout());
                }
                std::thread::sleep(Duration::from_millis(2));
            }
        }
        if let Some(worker) = worker.take() {
            worker.stop()?;
        }
        Ok(())
    }

    fn status(&self) -> Value {
        self.snapshot
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn request(&self, operation: &str, payload: &str) -> Result<String> {
        if payload.len() > 65536 {
            return Err(Error::invalid("请求不得超过 64 KiB"));
        }
        if self.closed.load(Ordering::Acquire) && operation != "status" {
            return Err(Error::unavailable());
        }
        if operation.starts_with("media.") {
            return self.media_request(operation, payload);
        }
        let value = match operation {
            "info" => {
                empty(payload)?;
                json!({"version":env!("CARGO_PKG_VERSION"), "protocol":ornova::PROTOCOL, "transport":ornova::TRANSPORT, "device_id":self.identity.device_id(),
                    "public_key":URL_SAFE_NO_PAD.encode(self.identity.public_key()),
                    "capabilities":{"direct_udp":true,"stun":false,"backend_api":true,
                    "route_selection":true,"device_connect":true,"control_plane":true,"tailscale_identity":self.tunnel.ready(),"tailscale":self.tunnel.ready(),"media_host":self.media_ready(true),"media_client":self.media_ready(false)},
                    "status":self.status()["status"]})
            }
            "status" => {
                empty(payload)?;
                self.status()
            }
            "transport_identity" => {
                empty(payload)?;
                serde_json::to_value(
                    self.identity
                        .transport_identity()
                        .map_err(oreach_mini_backend::failure)?,
                )
                .map_err(|_| Error::io())?
            }
            "export_identity" => {
                empty(payload)?;
                let _guard = self.active()?;
                json!({"pkcs8_pem":self.identity.to_pkcs8_pem().map_err(|_| Error::io())?})
            }
            "listen" => self.listen(parse(payload)?)?,
            "connect" => self.connect_selected(parse(payload)?)?,
            "routes" => self.routes.discover(
                parse(payload)?,
                &self.control,
                &self.tunnel,
                &self.identity,
            )?,
            "control_plane" => self.devices(payload)?,
            "tailnet_media" => self.tailnet_media_request(payload)?,
            "tailscale" => {
                let action: OperationName = parse(payload)?;
                if matches!(action.op.as_str(), "logout" | "stop") {
                    self.tailnet_media.cancel_all();
                    self.tailnet_media.stop(false)?;
                    let _worker = self.active()?;
                    self.connection_epoch.fetch_add(1, Ordering::AcqRel);
                    self.clear_tunnel_socket();
                    if self.status()["source"] == "tailscale" {
                        session::publish(&self.snapshot, json!({"status":"idle"}));
                    }
                }
                self.tunnel.request(payload, self)?
            }
            "probe" => self.probe(parse(payload)?)?,
            "disconnect" => {
                empty(payload)?;
                self.connection_epoch.fetch_add(1, Ordering::AcqRel);
                self.tailnet_media.cancel_all();
                let mut worker = self.active()?;
                for p in self.control.all() {
                    p.cancel_transport();
                }
                self.tunnel.cancel();
                self.clear_tunnel_socket();
                Self::stop(&mut worker)?;
                let idle = json!({"status":"idle"});
                session::publish(&self.snapshot, idle.clone());
                idle
            }
            "backend" => {
                // 后端请求有自己的时限，网络等待期间不占用 P2P worker 锁。
                drop(self.active()?);
                let input: backend::Input = parse(payload)?;
                self.control.backend(input)?
            }
            "media_host" | "media_client" => {
                return Err(Error::new("unsupported", "此版本未提供该传输或媒体能力"))
            }
            _ => return Err(Error::new("unsupported", "不支持此引擎操作")),
        };
        serde_json::to_string(&value).map_err(|_| Error::io())
    }

    fn listen(&self, input: ListenInput) -> Result<Value> {
        self.tailnet_media.cancel_all();
        let expected_peer = parse_peer(input.expected_peer_public_key.as_deref())?;
        let bind: SocketAddr = input
            .bind_addr
            .parse()
            .map_err(|_| Error::invalid("监听地址必须是 IP:端口"))?;
        let advertise: Option<IpAddr> = input
            .advertise_addr
            .map(|v| v.parse().map_err(|_| Error::invalid("发布地址必须是 IP")))
            .transpose()?;
        let advertise = match advertise {
            Some(ip) => Some(ip),
            None if bind.ip().is_unspecified() => {
                let socket =
                    UdpSocket::bind(SocketAddr::new(bind.ip(), 0)).map_err(|_| Error::io())?;
                let route: SocketAddr = if bind.is_ipv4() {
                    "192.0.2.1:9"
                } else {
                    "[2001:db8::1]:9"
                }
                .parse()
                .expect("固定地址有效");
                socket
                    .connect(route)
                    .map_err(|_| Error::invalid("无法选择网卡，请填写 advertise_addr"))?;
                Some(socket.local_addr().map_err(|_| Error::io())?.ip())
            }
            None => None,
        };
        if let Some(ip) = advertise {
            if ip.is_unspecified()
                || ip.is_multicast()
                || ip.is_ipv4() != bind.is_ipv4()
                || (!bind.ip().is_unspecified() && bind.ip() != ip)
            {
                return Err(Error::invalid("发布地址须为监听网卡同地址族的单播 IP"));
            }
        }
        let mut worker = self.active()?;
        self.connection_epoch.fetch_add(1, Ordering::AcqRel);
        self.tunnel.cancel();
        self.clear_tunnel_socket();
        Self::stop(&mut worker)?;
        let mini = match MiniBackend::bind_pinned(
            copy_identity(&self.identity)?,
            bind,
            advertise,
            expected_peer,
        ) {
            Ok(mini) => mini,
            Err(error) => {
                let error = Error::from(error);
                session::failed(&self.snapshot, &error);
                return Err(error);
            }
        };
        let result = json!({"invite":mini.invite,"expires_at":mini.expires_at,"address":mini.address.to_string(),"status":"listening"});
        session::publish(&self.snapshot, json!({"status":"listening"}));
        match lifecycle::listener(mini, self.snapshot.clone()) {
            Ok(started) => *worker = Some(started),
            Err(error) => {
                session::failed(&self.snapshot, &error);
                return Err(error);
            }
        }
        Ok(result)
    }

    pub(crate) fn connect_invite(
        &self,
        invite: String,
        expected_peer: Option<[u8; 32]>,
    ) -> Result<Value> {
        let parsed = ornova::Invitation::from_uri(&invite).map_err(oreach_mini_backend::failure)?;
        if parsed.expires_at() <= unix_seconds()? {
            return Err(Error::new("invitation_expired", "邀请已过期"));
        }
        if parsed.public_key() == self.identity.public_key() {
            return Err(Error::new("self_target", "不能远控本机"));
        }
        self.tailnet_media.cancel_all();
        let result = {
            let mut worker = self.active()?;
            self.connection_epoch.fetch_add(1, Ordering::AcqRel);
            self.tunnel.cancel();
            self.clear_tunnel_socket();
            Self::stop(&mut worker)?;
            session::publish(&self.snapshot, json!({"status":"connecting"}));
            match lifecycle::connector(&self.identity, invite, self.snapshot.clone(), expected_peer)
            {
                Ok((started, result)) => {
                    *worker = Some(started);
                    result
                }
                Err(error) => {
                    session::failed(&self.snapshot, &error);
                    return Err(error);
                }
            }
        };
        let connected = result
            .recv_timeout(session::CONNECT_TIMEOUT + Duration::from_secs(2))
            .map_err(|_| Error::timeout())??;
        let _guard = self.active()?;
        if self.status() != connected {
            return Err(Error::unavailable());
        }
        Ok(connected)
    }

    fn probe(&self, input: ProbeInput) -> Result<Value> {
        if input.message.len() > diagnostic::MAX_MESSAGE {
            return Err(Error::invalid("诊断消息不得超过 495 个 UTF-8 字节"));
        }
        let (reply, result) = mpsc::sync_channel(1);
        let bound_session;
        {
            let worker = self.active()?;
            let before = self.status();
            bound_session = before["session_id"].clone();
            if before["grant"] == "media_session" {
                return Err(Error::new("permission_denied", "媒体连接不提供诊断读者"));
            }
            if before["status"] != "connected" {
                return Err(Error::unavailable());
            }
            worker
                .as_ref()
                .ok_or_else(Error::unavailable)?
                .commands
                .try_send(session::Command::Probe {
                    message: input.message,
                    reply,
                })
                .map_err(|_| Error::unavailable())?;
        }
        let value = result
            .recv_timeout(session::PROBE_TIMEOUT + Duration::from_secs(2))
            .map_err(|_| Error::timeout())??;
        let status = self.status();
        if status["status"] != "connected" || status["session_id"] != bound_session {
            return Err(Error::unavailable());
        }
        let mut value = value;
        for field in ["route_id", "path", "peer_device_id", "session_id"] {
            if let Some(v) = status.get(field) {
                value[field] = v.clone();
            }
        }
        value["measured_at"] = json!(control_plane::millis());
        value["measurement_state"] = json!("success");
        value["target"] = json!("device");
        Ok(value)
    }

    /// 受信平台壳配置官方来源；不得从邀请或远端消息调用。
    pub fn configure_official_origin(&self, origin: &str) -> Result<()> {
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        self.control.configure_official(origin)
    }
    pub fn configure_tailscale(
        &self,
        library_path: std::path::PathBuf,
        config: oreach_tunnel::Config,
    ) -> Result<()> {
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        self.tunnel.configure(library_path, config)
    }
    pub fn authenticated_session(&self) -> Result<control_plane::AuthenticatedSessionRef> {
        let r = self
            .authenticated
            .lock()
            .map_err(|_| Error::io())?
            .clone()
            .ok_or_else(Error::unavailable)?;
        r.validate()?;
        Ok(r)
    }
    /// 媒体传输层可取得真实TS socket；该资源不授予媒体或输入权限。
    pub fn tailscale_socket(&self, route_id: &str) -> Result<oreach_tunnel::Socket> {
        let guard = self.tunnel_socket.lock().map_err(|_| Error::io())?;
        let (id, socket) = guard.as_ref().ok_or_else(Error::unavailable)?;
        if id != route_id || !self.tunnel.ready() {
            return Err(Error::new("route_unavailable", "TS线路已失效"));
        }
        Ok(socket.clone())
    }
    fn clear_tunnel_socket(&self) {
        if let Some((_, socket)) = self
            .tunnel_socket
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            let _ = socket.close();
        }
    }

    pub fn try_shutdown(&self) -> Result<()> {
        self.tailnet_media.cancel_all();
        let tailnet = self.tailnet_media.stop(true);
        let media = self.stop_media();
        self.closed.store(true, Ordering::Release);
        self.connection_epoch.fetch_add(1, Ordering::AcqRel);
        self.control.shutdown();
        self.tunnel.shutdown();
        self.clear_tunnel_socket();
        let mut worker = self.worker.lock().unwrap_or_else(|e| e.into_inner());
        let stopped = Self::stop(&mut worker);
        drop(worker);
        session::publish(&self.snapshot, json!({"status":"closed"}));
        tailnet.and(media).and(stopped)
    }

    pub fn shutdown(&self) {
        let _ = self.try_shutdown();
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        self.shutdown();
    }
}

fn parse_peer(value: Option<&str>) -> Result<Option<[u8; 32]>> {
    value
        .map(|value| {
            if value.len() != 43 {
                return Err(Error::invalid("对端公钥必须是 32 字节 base64url"));
            }
            URL_SAFE_NO_PAD
                .decode(value)
                .map_err(|_| Error::invalid("对端公钥格式无效"))?
                .try_into()
                .map_err(|_| Error::invalid("对端公钥必须是 32 字节"))
        })
        .transpose()
}
