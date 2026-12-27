// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    native::{Handle, Native},
    types::{HandleResult, Request},
    Config, Error, Measurement, ReadResult, Snapshot, MAX_IO,
};
use std::{path::Path, sync::Arc};

#[derive(Clone)]
pub struct TunnelEngine {
    native: Arc<Native>,
}
impl TunnelEngine {
    pub fn assist_key(&self) -> Result<(crate::AssistLink, String), Error> {
        crate::AssistLink::key(self.native.clone())
    }
    pub fn assist_listen(
        &self,
        peer: &str,
        port: u16,
    ) -> Result<(crate::AssistLink, String, std::net::SocketAddr), Error> {
        crate::AssistLink::listen(self.native.clone(), peer, port)
    }
    pub fn network_update(&self, state: &crate::NetworkState) -> Result<(), Error> {
        let mut req = Request::new("network_update", 0, 0, 0);
        req.network_state = Some(state);
        let _: serde_json::Value = self.native.call(&req)?;
        Ok(())
    }
    /// 仅加载随应用分发的可信原生库绝对路径；成功后可向上层报告可用能力。
    pub fn load(path: impl AsRef<Path>) -> Result<Self, Error> {
        Ok(Self {
            native: Native::load(path.as_ref())?,
        })
    }
    pub fn create(&self, config: &Config) -> Result<Node, Error> {
        let mut req = Request::new("create", 0, 0, 0);
        req.config = Some(config);
        let result: HandleResult = self.native.call(&req)?;
        Ok(Node(Arc::new(Handle {
            native: self.native.clone(),
            id: result.handle,
        })))
    }
    pub fn cancellation(&self) -> Result<Cancellation, Error> {
        let result: HandleResult = self.native.call(&Request::new("cancel_new", 0, 0, 0))?;
        Ok(Cancellation(Arc::new(Handle {
            native: self.native.clone(),
            id: result.handle,
        })))
    }
}
#[derive(Clone)]
pub struct Cancellation(Arc<Handle>);
impl Cancellation {
    pub fn cancel(&self) -> Result<(), Error> {
        let _: serde_json::Value = self
            .0
            .native
            .call(&Request::new("cancel", self.0.id, 0, 0))?;
        Ok(())
    }
}
fn cancel_id(value: Option<&Cancellation>) -> u64 {
    value.map(|c| c.0.id).unwrap_or(0)
}

#[derive(Clone)]
pub struct Node(Arc<Handle>);
impl Node {
    pub fn start(&self, timeout_ms: u32, cancel: Option<&Cancellation>) -> Result<Snapshot, Error> {
        self.0.native.call(&Request::new(
            "start",
            self.0.id,
            timeout_ms,
            cancel_id(cancel),
        ))
    }
    pub fn snapshot(&self, timeout_ms: u32) -> Result<Snapshot, Error> {
        self.0
            .native
            .call(&Request::new("snapshot", self.0.id, timeout_ms, 0))
    }
    pub fn rename(
        &self,
        hostname: &str,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<Snapshot, Error> {
        let mut req = Request::new("rename", self.0.id, timeout_ms, cancel_id(cancel));
        req.hostname = Some(hostname);
        self.0.native.call(&req)
    }
    pub fn login_interactive(
        &self,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<Snapshot, Error> {
        self.0.native.call(&Request::new(
            "login_interactive",
            self.0.id,
            timeout_ms,
            cancel_id(cancel),
        ))
    }
    /// 借用凭据；序列化请求在返回后清零，不实现 Debug 或请求日志。
    pub fn login_auth_key(
        &self,
        key: &str,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<Snapshot, Error> {
        let mut req = Request::new("login_auth_key", self.0.id, timeout_ms, cancel_id(cancel));
        req.auth_key = Some(key);
        self.0.native.call(&req)
    }
    pub fn logout(
        &self,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<Snapshot, Error> {
        self.0.native.call(&Request::new(
            "logout",
            self.0.id,
            timeout_ms,
            cancel_id(cancel),
        ))
    }
    /// stop 终止此实例并关闭子句柄；重新启动须用相同 state_dir 创建新 Node。
    pub fn stop(&self, timeout_ms: u32) -> Result<Snapshot, Error> {
        self.0
            .native
            .call(&Request::new("stop", self.0.id, timeout_ms, 0))
    }
    pub fn ping(
        &self,
        peer_id: &str,
        ip: Option<&str>,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<Measurement, Error> {
        let mut req = Request::new("ping", self.0.id, timeout_ms, cancel_id(cancel));
        req.peer_id = Some(peer_id);
        req.ip = ip;
        self.0.native.call(&req)
    }
    /// network 只能为 tcp 或 udp；地址必须属于指定 peer，不通过系统 socket 连接。
    pub fn dial(
        &self,
        network: &str,
        peer_id: &str,
        ip: Option<&str>,
        port: u16,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<Socket, Error> {
        let mut req = Request::new("dial", self.0.id, timeout_ms, cancel_id(cancel));
        req.network = Some(network);
        req.peer_id = Some(peer_id);
        req.ip = ip;
        req.port = Some(port);
        let value: HandleResult = self.0.native.call(&req)?;
        Ok(Socket::from_result(self.0.native.clone(), value))
    }
    pub fn listen_tcp(
        &self,
        ip: Option<&str>,
        port: u16,
        timeout_ms: u32,
    ) -> Result<Listener, Error> {
        let value = self.listen("tcp", ip, port, timeout_ms)?;
        Ok(Listener {
            handle: Arc::new(Handle {
                native: self.0.native.clone(),
                id: value.handle,
            }),
            local_address: value.local_address,
        })
    }
    pub fn listen_udp(
        &self,
        ip: Option<&str>,
        port: u16,
        timeout_ms: u32,
    ) -> Result<Socket, Error> {
        Ok(Socket::from_result(
            self.0.native.clone(),
            self.listen("udp", ip, port, timeout_ms)?,
        ))
    }
    fn listen(
        &self,
        network: &str,
        ip: Option<&str>,
        port: u16,
        timeout_ms: u32,
    ) -> Result<HandleResult, Error> {
        let mut req = Request::new("listen", self.0.id, timeout_ms, 0);
        req.network = Some(network);
        req.ip = ip;
        req.port = Some(port);
        self.0.native.call(&req)
    }
}
#[derive(Clone)]
pub struct Listener {
    handle: Arc<Handle>,
    pub local_address: String,
}
impl Listener {
    pub fn accept(&self, timeout_ms: u32, cancel: Option<&Cancellation>) -> Result<Socket, Error> {
        let result = self.handle.native.call(&Request::new(
            "accept",
            self.handle.id,
            timeout_ms,
            cancel_id(cancel),
        ))?;
        Ok(Socket::from_result(self.handle.native.clone(), result))
    }
    pub fn close(&self) -> Result<(), Error> {
        close(&self.handle)
    }
}
#[derive(Clone)]
pub struct Socket {
    handle: Arc<Handle>,
    pub local_address: String,
}
impl Socket {
    fn from_result(native: Arc<Native>, value: HandleResult) -> Self {
        Self {
            handle: Arc::new(Handle {
                native,
                id: value.handle,
            }),
            local_address: value.local_address,
        }
    }
    /// 当前 UDP socket 的用户态接收缓冲与溢出计数；旧原生库返回 unsupported/invalid_request。
    pub fn udp_statistics(&self) -> Result<crate::UdpStatistics, Error> {
        self.handle
            .native
            .call(&Request::new("udp_statistics", self.handle.id, 0, 0))
    }
    pub fn read(
        &self,
        buffer: &mut [u8],
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<ReadResult, Error> {
        if buffer.is_empty() || buffer.len() > MAX_IO {
            return Err(Error::local(
                "invalid_request",
                "读取缓冲区长度必须为 1–65536",
            ));
        }
        let raw = unsafe {
            (self.handle.native.read)(
                self.handle.id,
                buffer.as_mut_ptr(),
                buffer.len(),
                timeout_ms,
                cancel_id(cancel),
            )
        };
        self.handle.native.decode(raw)
    }
    /// 已连接 socket 的 to 为 None；UDP 监听器使用 read 返回的 from 回包。
    pub fn write(
        &self,
        data: &[u8],
        to: Option<&str>,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<usize, Error> {
        if data.len() > MAX_IO {
            return Err(Error::local("invalid_request", "写入长度超过 65536"));
        }
        let address = to.unwrap_or("");
        let raw = unsafe {
            (self.handle.native.write)(
                self.handle.id,
                data.as_ptr(),
                data.len(),
                address.as_ptr().cast(),
                address.len(),
                timeout_ms,
                cancel_id(cancel),
            )
        };
        let result: ReadResult = self.handle.native.decode(raw)?;
        Ok(result.count)
    }
    /// 发送TCP FIN并保留反向读取；成功后重复调用幂等，UDP返回unsupported。
    /// 等待既有写操作计入同一预算，取消或close/stop/logout会唤醒排队。
    pub fn shutdown_write(
        &self,
        timeout_ms: u32,
        cancel: Option<&Cancellation>,
    ) -> Result<(), Error> {
        let shutdown = self
            .handle
            .native
            .shutdown_write
            .ok_or_else(|| Error::local("unsupported", "tsnet原生库缺少写方向半关闭入口"))?;
        let raw = unsafe { shutdown(self.handle.id, timeout_ms, cancel_id(cancel)) };
        let _: ReadResult = self.handle.native.decode(raw)?;
        Ok(())
    }
    pub fn close(&self) -> Result<(), Error> {
        close(&self.handle)
    }
}
fn close(handle: &Handle) -> Result<(), Error> {
    let _: serde_json::Value = handle
        .native
        .call(&Request::new("close", handle.id, 0, 0))?;
    Ok(())
}
