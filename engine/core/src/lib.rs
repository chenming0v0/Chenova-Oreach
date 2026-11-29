// SPDX-License-Identifier: AGPL-3.0-only
mod backend;
pub mod coordination;
mod diagnostic;
mod error;
mod lifecycle;
mod media;
mod session;
mod trust;

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
pub use error::{Error, Result};
use oreach_mini_backend::{copy_identity, expires_at, unix_seconds, MiniBackend};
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
    worker: Mutex<Option<session::Worker>>,
    snapshot: session::Snapshot,
    closed: AtomicBool,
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
    invite: String,
    expected_peer_public_key: Option<String>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ProbeInput {
    message: String,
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
            worker: Mutex::new(None),
            snapshot: Arc::new(Mutex::new(json!({"status":"idle"}))),
            closed: AtomicBool::new(false),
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
        let value = match operation {
            "info" => {
                empty(payload)?;
                json!({"version":env!("CARGO_PKG_VERSION"), "protocol":ornova::PROTOCOL, "transport":ornova::TRANSPORT, "device_id":self.identity.device_id(),
                    "public_key":URL_SAFE_NO_PAD.encode(self.identity.public_key()),
                    "capabilities":{"direct_udp":true,"stun":false,"backend_api":true,
                    "tailscale":oreach_tunnel::TAILSCALE_SUPPORTED,"media_host":media::HOST_SUPPORTED,"media_client":media::CLIENT_SUPPORTED},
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
            "connect" => self.connect(parse(payload)?)?,
            "probe" => self.probe(parse(payload)?)?,
            "disconnect" => {
                empty(payload)?;
                let mut worker = self.active()?;
                Self::stop(&mut worker)?;
                let idle = json!({"status":"idle"});
                session::publish(&self.snapshot, idle.clone());
                idle
            }
            "backend" => {
                // 后端请求有自己的时限，网络等待期间不占用 P2P worker 锁。
                drop(self.active()?);
                backend::request(parse(payload)?)?
            }
            "tailscale" | "media_host" | "media_client" => {
                return Err(Error::new("unsupported", "此版本未提供该传输或媒体能力"))
            }
            _ => return Err(Error::new("unsupported", "不支持此引擎操作")),
        };
        serde_json::to_string(&value).map_err(|_| Error::io())
    }

    fn listen(&self, input: ListenInput) -> Result<Value> {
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

    fn connect(&self, input: ConnectInput) -> Result<Value> {
        let expected_peer = parse_peer(input.expected_peer_public_key.as_deref())?;
        if expires_at(&input.invite)? <= unix_seconds()? {
            return Err(Error::new("invitation_expired", "邀请已过期"));
        }
        let result = {
            let mut worker = self.active()?;
            Self::stop(&mut worker)?;
            session::publish(&self.snapshot, json!({"status":"connecting"}));
            match lifecycle::connector(
                &self.identity,
                input.invite,
                self.snapshot.clone(),
                expected_peer,
            ) {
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
        {
            let worker = self.active()?;
            if self.status()["status"] != "connected" {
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
        result
            .recv_timeout(session::PROBE_TIMEOUT + Duration::from_secs(2))
            .map_err(|_| Error::timeout())?
    }

    pub fn shutdown(&self) {
        let mut worker = self.worker.lock().unwrap_or_else(|e| e.into_inner());
        self.closed.store(true, Ordering::Release);
        let _ = Self::stop(&mut worker);
        session::publish(&self.snapshot, json!({"status":"closed"}));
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
