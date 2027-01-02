// SPDX-License-Identifier: AGPL-3.0-only
use crate::{Error, Result};
use oreach_tunnel::{Cancellation, Config, Node, Socket, TunnelEngine};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
};
use zeroize::Zeroizing;

#[derive(Default)]
pub(crate) struct Tunnel {
    trusted: Mutex<Option<(PathBuf, Config)>>,
    state: Mutex<Option<Arc<Runtime>>>,
    network: Mutex<Option<oreach_tunnel::NetworkState>>,
    assist_library: Mutex<Option<TunnelEngine>>,
    initialize: Mutex<()>,
    closed: AtomicBool,
}
pub(crate) struct Runtime {
    pub(crate) engine: TunnelEngine,
    pub node: Node,
    pub bindings: crate::tailnet_media::bindings::Bindings,
    pub epoch: String,
    pub generation: std::sync::atomic::AtomicU64,
    operation: Mutex<()>,
    cancel: Mutex<Option<Cancellation>>,
    stopped: AtomicBool,
    sockets: Mutex<Vec<Socket>>,
}
#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum Input {
    Initialize {
        library_path: Option<String>,
        state_dir: Option<String>,
        hostname: Option<String>,
        control_url: Option<String>,
        network_state: Option<NetworkState>,
    },
    Snapshot {
        timeout_ms: Option<u32>,
    },
    Refresh {
        timeout_ms: Option<u32>,
    },
    LoginInteractive {
        timeout_ms: Option<u32>,
    },
    LoginAuthKey {
        auth_key: String,
        timeout_ms: Option<u32>,
    },
    Rename {
        hostname: String,
        timeout_ms: Option<u32>,
    },
    Logout {
        timeout_ms: Option<u32>,
    },
    Ping {
        peer_id: String,
        ip: Option<String>,
        timeout_ms: Option<u32>,
    },
    Cancel,
    Stop {
        timeout_ms: Option<u32>,
    },
    NetworkUpdate {
        network_state: NetworkState,
    },
}
fn error(e: oreach_tunnel::Error) -> Error {
    Error::new(&e.code, &e.message)
}
fn timeout(v: Option<u32>) -> Result<u32> {
    let n = v.unwrap_or(10000);
    if !(1..=60000).contains(&n) {
        return Err(Error::invalid("timeout_ms须为1至60000"));
    }
    Ok(n)
}
impl Tunnel {
    /// 仅供平台安装路径入口调用；远端JSON无法设置该信任记录。
    pub fn configure(&self, path: PathBuf, config: Config) -> Result<()> {
        if !path.is_absolute() || !PathBuf::from(&config.state_dir).is_absolute() {
            return Err(Error::invalid("隧道库和身份目录须为绝对路径"));
        }
        if self.state.lock().map_err(|_| Error::io())?.is_some() {
            return Err(Error::new("invalid_state", "隧道已初始化"));
        }
        *self.trusted.lock().map_err(|_| Error::io())? = Some((path, config));
        Ok(())
    }
    pub(crate) fn assist_engine(&self) -> Result<TunnelEngine> {
        let path = self
            .trusted
            .lock()
            .map_err(|_| Error::io())?
            .as_ref()
            .map(|(path, _)| path.clone())
            .ok_or_else(|| Error::new("unsupported", "缺少平台配置的 Tailscale 运行库"))?;
        let engine = TunnelEngine::load(path).map_err(error)?;
        if let Some(state) = self.network.lock().map_err(|_| Error::io())?.as_ref() {
            engine.network_update(state).map_err(error)?;
        }
        *self.assist_library.lock().map_err(|_| Error::io())? = Some(engine.clone());
        Ok(engine)
    }
    pub fn ready(&self) -> bool {
        self.runtime().is_ok()
    }
    pub fn runtime(&self) -> Result<Arc<Runtime>> {
        let r = self
            .state
            .lock()
            .map_err(|_| Error::io())?
            .clone()
            .ok_or_else(|| Error::new("unsupported", "平台尚未初始化可信隧道"))?;
        r.check()?;
        Ok(r)
    }
    pub fn request(&self, payload: &str, owner: &crate::Engine) -> Result<Value> {
        let input: Input = crate::parse(payload)?;
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        if let Input::Initialize {
            library_path,
            state_dir,
            hostname,
            control_url,
            network_state,
        } = input
        {
            let _init = self
                .initialize
                .try_lock()
                .map_err(|_| Error::new("invalid_state", "隧道正在初始化"))?;
            let (path, config) = self
                .trusted
                .lock()
                .map_err(|_| Error::io())?
                .clone()
                .ok_or_else(|| {
                    Error::new("permission_denied", "隧道初始化必须先由可信平台入口配置")
                })?;
            if library_path
                .as_ref()
                .is_some_and(|p| std::path::Path::new(p) != path)
                || state_dir.as_ref().is_some_and(|p| p != &config.state_dir)
                || hostname.as_ref().is_some_and(|p| p != &config.hostname)
                || control_url
                    .as_ref()
                    .is_some_and(|p| Some(p) != config.control_url.as_ref())
            {
                return Err(Error::new("permission_denied", "JSON不能覆盖平台隧道配置"));
            }
            if self.state.lock().map_err(|_| Error::io())?.is_some() {
                return Err(Error::new("invalid_state", "隧道已经初始化"));
            }
            let engine = TunnelEngine::load(path).map_err(error)?;
            if let Some(state) = network_state {
                engine.network_update(&state.into()).map_err(error)?;
            }
            let bindings_path =
                std::path::Path::new(&config.state_dir).join("oreach_tailnet_bindings.json");
            let node = engine.create(&config).map_err(error)?;
            let runtime = Arc::new(Runtime {
                engine,
                node,
                bindings: crate::tailnet_media::bindings::Bindings::new(owner, Some(bindings_path)),
                epoch: crate::control_plane::random_id()?,
                generation: std::sync::atomic::AtomicU64::new(0),
                operation: Mutex::new(()),
                cancel: Mutex::new(None),
                stopped: AtomicBool::new(false),
                sockets: Mutex::new(Vec::new()),
            });
            *self.state.lock().map_err(|_| Error::io())? = Some(runtime.clone());
            let value = match runtime.run_snapshot(owner, |r, c| r.node.start(10000, Some(c))) {
                Ok(v) => v,
                Err(e) => {
                    runtime.stop();
                    self.state.lock().map_err(|_| Error::io())?.take();
                    return Err(e);
                }
            };
            if self.closed.load(Ordering::Acquire) {
                runtime.stop();
                return Err(Error::unavailable());
            }
            return Ok(value);
        }
        if let Input::NetworkUpdate { network_state } = input {
            let network = network_state.into();
            if let Ok(r) = self.runtime() {
                r.engine.network_update(&network).map_err(error)?;
            } else if let Some(engine) = self
                .assist_library
                .lock()
                .map_err(|_| Error::io())?
                .as_ref()
            {
                engine.network_update(&network).map_err(error)?;
            }
            *self.network.lock().map_err(|_| Error::io())? = Some(network);
            return Ok(json!({}));
        }
        let r = self.runtime()?;
        match input {
            Input::Initialize { .. } => unreachable!(),
            Input::Snapshot { timeout_ms } => {
                let t = timeout(timeout_ms)?;
                r.run_snapshot(owner, |r, _| r.node.snapshot(t.min(1000)))
            }
            Input::Refresh { timeout_ms } => {
                let t = timeout(timeout_ms)?;
                r.bindings.reset_backoff();
                r.run_snapshot(owner, |r, _| r.node.snapshot(t.min(1000)))
            }
            Input::LoginInteractive { timeout_ms } => {
                let t = timeout(timeout_ms)?;
                r.run_snapshot(owner, |r, c| r.node.login_interactive(t, Some(c)))
            }
            Input::Rename {
                hostname,
                timeout_ms,
            } => {
                let t = timeout(timeout_ms)?;
                r.run_snapshot(owner, |r, c| r.node.rename(&hostname, t, Some(c)))
            }
            Input::LoginAuthKey {
                auth_key,
                timeout_ms,
            } => {
                let key = Zeroizing::new(auth_key);
                let t = timeout(timeout_ms)?;
                r.run_snapshot(owner, |r, c| r.node.login_auth_key(&key, t, Some(c)))
            }
            Input::Logout { timeout_ms } => {
                r.generation.fetch_add(1, Ordering::AcqRel);
                r.bindings.clear();
                r.cancel();
                r.close_sockets();
                let end = std::time::Instant::now() + std::time::Duration::from_millis(900);
                let _lock = loop {
                    match r.operation.try_lock() {
                        Ok(lock) => break lock,
                        Err(std::sync::TryLockError::WouldBlock)
                            if std::time::Instant::now() < end =>
                        {
                            std::thread::sleep(std::time::Duration::from_millis(10))
                        }
                        Err(_) => return Err(Error::new("invalid_state", "隧道取消尚未完成")),
                    }
                };
                let result = r
                    .node
                    .logout(timeout(timeout_ms)?.min(1000), None)
                    .map_err(error);
                // 登出期间读取到旧snapshot的选线也必须失效。
                r.generation.fetch_add(1, Ordering::AcqRel);
                serde_json::to_value(result?).map_err(|_| Error::io())
            }
            Input::Ping {
                peer_id,
                ip,
                timeout_ms,
            } => {
                let t = timeout(timeout_ms)?;
                let result = r.run(|r, c| r.node.ping(&peer_id, ip.as_deref(), t, Some(c)))?;
                serde_json::to_value(result).map_err(|_| Error::io())
            }
            Input::Cancel => {
                r.cancel();
                Ok(json!({}))
            }
            Input::Stop { timeout_ms } => {
                let t = timeout(timeout_ms)?.min(1000);
                r.stopped.store(true, Ordering::Release);
                r.cancel();
                r.close_sockets();
                let result = r.node.stop(t).map_err(error);
                self.state.lock().map_err(|_| Error::io())?.take();
                serde_json::to_value(result?).map_err(|_| Error::io())
            }
            Input::NetworkUpdate { .. } => unreachable!(),
        }
    }
    pub fn cancel(&self) {
        if let Ok(r) = self.runtime() {
            r.cancel();
        }
    }
    pub fn shutdown(&self) {
        self.closed.store(true, Ordering::Release);
        if let Some(r) = self.state.lock().unwrap_or_else(|e| e.into_inner()).take() {
            r.stop();
        }
    }
}
impl Runtime {
    pub fn check(&self) -> Result<()> {
        if self.stopped.load(Ordering::Acquire) {
            Err(Error::new("route_unavailable", "隧道实例已停止"))
        } else {
            Ok(())
        }
    }
    fn cancel(&self) {
        if let Some(c) = self
            .cancel
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = c.cancel();
        }
    }
    fn close_sockets(&self) {
        for s in self
            .sockets
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .drain(..)
        {
            let _ = s.close();
        }
    }
    fn stop(&self) {
        self.stopped.store(true, Ordering::Release);
        self.cancel();
        self.close_sockets();
        let _ = self.node.stop(800);
    }
    fn run_snapshot(
        self: &Arc<Self>,
        owner: &crate::Engine,
        call: impl FnOnce(
            &Self,
            &Cancellation,
        ) -> std::result::Result<oreach_tunnel::Snapshot, oreach_tunnel::Error>,
    ) -> Result<Value> {
        let generation = self.generation.load(Ordering::Acquire);
        let snapshot = self.run(call)?;
        let mut value = serde_json::to_value(&snapshot).map_err(|_| Error::io())?;
        self.bindings.project(
            self,
            generation,
            &owner.tailnet_media,
            &snapshot,
            &mut value,
        );
        self.check()?;
        if self.generation.load(Ordering::Acquire) != generation {
            return Err(Error::new("cancelled", "隧道身份已退出"));
        }
        Ok(value)
    }
    fn run<T>(
        &self,
        call: impl FnOnce(&Self, &Cancellation) -> std::result::Result<T, oreach_tunnel::Error>,
    ) -> Result<T> {
        let _op = self
            .operation
            .try_lock()
            .map_err(|_| Error::new("invalid_state", "隧道已有操作进行中"))?;
        self.check()?;
        let cancel = self.engine.cancellation().map_err(error)?;
        *self.cancel.lock().map_err(|_| Error::io())? = Some(cancel.clone());
        let generation = self.generation.load(Ordering::Acquire);
        let result = call(self, &cancel).map_err(error);
        self.cancel.lock().map_err(|_| Error::io())?.take();
        if self.generation.load(Ordering::Acquire) != generation {
            return Err(Error::new("cancelled", "隧道身份已退出"));
        }
        self.check()?;
        result
    }
    pub fn snapshot(&self) -> Result<oreach_tunnel::Snapshot> {
        self.check()?;
        self.node.snapshot(1000).map_err(error)
    }
    pub fn dial(&self, peer: &str, network: &str, port: u16, generation: u64) -> Result<Socket> {
        let _op = self
            .operation
            .try_lock()
            .map_err(|_| Error::new("invalid_state", "隧道已有操作进行中"))?;
        self.check()?;
        let cancel = self.engine.cancellation().map_err(error)?;
        *self.cancel.lock().map_err(|_| Error::io())? = Some(cancel.clone());
        if self.generation.load(Ordering::Acquire) != generation {
            self.cancel.lock().map_err(|_| Error::io())?.take();
            return Err(Error::new("route_unavailable", "隧道选线身份已退出"));
        }
        let result = self
            .node
            .dial(network, peer, None, port, 8000, Some(&cancel))
            .map_err(error);
        self.cancel.lock().map_err(|_| Error::io())?.take();
        let socket = result?;
        let mut sockets = self.sockets.lock().map_err(|_| Error::io())?;
        if self.check().is_err() || self.generation.load(Ordering::Acquire) != generation {
            let _ = socket.close();
            return Err(Error::new("cancelled", "隧道身份已退出"));
        }
        for old in sockets.drain(..) {
            let _ = old.close();
        }
        sockets.push(socket.clone());
        Ok(socket)
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NetworkState {
    default_interface: String,
    default_gateway: String,
    interfaces: Vec<NetworkInterface>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NetworkInterface {
    index: u32,
    mtu: u32,
    name: String,
    up: bool,
    loopback: bool,
    multicast: bool,
    point_to_point: bool,
    addresses: Vec<String>,
}
impl From<NetworkState> for oreach_tunnel::NetworkState {
    fn from(v: NetworkState) -> Self {
        Self {
            default_interface: v.default_interface,
            default_gateway: v.default_gateway,
            interfaces: v
                .interfaces
                .into_iter()
                .map(|i| oreach_tunnel::NetworkInterface {
                    index: i.index,
                    mtu: i.mtu,
                    name: i.name,
                    up: i.up,
                    loopback: i.loopback,
                    multicast: i.multicast,
                    point_to_point: i.point_to_point,
                    addresses: i.addresses,
                })
                .collect(),
        }
    }
}
