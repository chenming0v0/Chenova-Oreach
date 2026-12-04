// SPDX-License-Identifier: AGPL-3.0-only
use crate::{Error, Result};
use oreach_tunnel::{Cancellation, Socket, TunnelEngine};
use serde::{de::DeserializeOwned, Serialize};
use std::{
    net::SocketAddr,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
use zeroize::Zeroizing;

pub(crate) const MAX_FRAME: usize = 65536;
/// 一个连接只有一个Reader；取消句柄不经过读写锁。
pub(crate) struct Channel {
    socket: Mutex<Option<Socket>>,
    write_gate: Mutex<()>,
    cancellation: Cancellation,
    stopped: AtomicBool,
}
pub(crate) struct Reader {
    channel: Arc<Channel>,
    bytes: Zeroizing<Vec<u8>>,
    size: Option<usize>,
    pub(crate) source: Option<SocketAddr>,
}
impl Channel {
    pub(crate) fn new(runtime: &TunnelEngine) -> Result<Arc<Self>> {
        Ok(Arc::new(Self {
            socket: Mutex::new(None),
            write_gate: Mutex::new(()),
            cancellation: runtime.cancellation().map_err(error)?,
            stopped: AtomicBool::new(false),
        }))
    }
    pub(crate) fn token(&self) -> &Cancellation {
        &self.cancellation
    }
    pub(crate) fn install(&self, socket: Socket) -> Result<()> {
        let mut slot = self.socket.lock().unwrap();
        if self.stopped() || slot.is_some() {
            let _ = socket.close();
            return Err(Error::new("cancelled", "Tailnet控制连接已取消"));
        }
        *slot = Some(socket);
        Ok(())
    }
    pub(crate) fn socket(&self) -> Result<Socket> {
        self.socket
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| Error::new("unavailable", "控制连接尚未建立"))
    }
    pub(crate) fn stopped(&self) -> bool {
        self.stopped.load(Ordering::Acquire)
    }
    pub(crate) fn cancel(&self) {
        if self.stopped.swap(true, Ordering::AcqRel) {
            return;
        }
        let _ = self.cancellation.cancel();
        if let Some(socket) = self.socket.lock().unwrap().as_ref() {
            let _ = socket.close();
        }
    }
    pub(crate) fn send(&self, value: &impl Serialize) -> Result<()> {
        let bytes =
            Zeroizing::new(serde_json::to_vec(value).map_err(|_| Error::invalid("控制消息无效"))?);
        self.send_bytes(&bytes)
    }
    pub(crate) fn send_bytes(&self, bytes: &[u8]) -> Result<()> {
        if bytes.is_empty() || bytes.len() > MAX_FRAME {
            return Err(Error::invalid("控制帧大小无效"));
        }
        let deadline = Instant::now() + Duration::from_secs(2);
        let _guard = loop {
            if self.stopped() {
                return Err(Error::new("cancelled", "控制连接已取消"));
            }
            if let Ok(guard) = self.write_gate.try_lock() {
                break guard;
            }
            if Instant::now() >= deadline {
                return Err(Error::timeout());
            }
            std::thread::sleep(Duration::from_millis(2));
        };
        let socket = self.socket()?;
        let mut frame = Zeroizing::new(Vec::with_capacity(bytes.len() + 4));
        frame.extend_from_slice(&(bytes.len() as u32).to_be_bytes());
        frame.extend_from_slice(bytes);
        let mut offset = 0;
        while offset < frame.len() {
            if self.stopped() || Instant::now() >= deadline {
                self.cancel();
                return Err(Error::new("cancelled", "控制帧发送未完成"));
            }
            let end = (offset + 16384).min(frame.len());
            match socket.write(&frame[offset..end], None, 100, Some(&self.cancellation)) {
                Ok(0) => {
                    self.cancel();
                    return Err(Error::new("transport_closed", "控制连接已结束"));
                }
                Ok(n) => offset += n,
                Err(e) => {
                    offset += e.transferred;
                    if e.code != "timeout" {
                        self.cancel();
                        return Err(error(e));
                    }
                }
            }
        }
        Ok(())
    }
}
impl Drop for Channel {
    fn drop(&mut self) {
        self.cancel();
    }
}
impl Reader {
    pub(crate) fn new(channel: Arc<Channel>) -> Self {
        Self {
            channel,
            bytes: Zeroizing::new(Vec::new()),
            size: None,
            source: None,
        }
    }
    pub(crate) fn receive<T: DeserializeOwned>(&mut self, timeout: Duration) -> Result<T> {
        let body = self.frame(timeout)?;
        serde_json::from_slice(&body).map_err(|_| Error::invalid("Tailnet控制消息字段或版本无效"))
    }
    pub(crate) fn frame(&mut self, timeout: Duration) -> Result<Zeroizing<Vec<u8>>> {
        let deadline = Instant::now() + timeout;
        if self.size.is_none() {
            let head = self.exact(4, deadline)?;
            let size = u32::from_be_bytes(head[..].try_into().unwrap()) as usize;
            if size == 0 || size > MAX_FRAME {
                return Err(Error::invalid("控制帧长度无效"));
            }
            self.size = Some(size);
        }
        let body = self.exact(self.size.unwrap(), deadline)?;
        self.size = None;
        Ok(body)
    }
    fn exact(&mut self, count: usize, deadline: Instant) -> Result<Zeroizing<Vec<u8>>> {
        while self.bytes.len() < count {
            if self.channel.stopped() {
                return Err(Error::new("cancelled", "控制连接已取消"));
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(Error::timeout());
            }
            let mut buffer = Zeroizing::new(vec![0; 16384]);
            let value = self.channel.socket()?.read(
                &mut buffer,
                remaining.as_millis().clamp(1, 100) as u32,
                Some(self.channel.token()),
            );
            let value = match value {
                Err(e) if e.code == "timeout" => continue,
                Err(e) => return Err(error(e)),
                Ok(value) => value,
            };
            let from: SocketAddr = value
                .from
                .parse()
                .map_err(|_| Error::new("unauthorized", "缺少真实连接源"))?;
            if self.source.is_some_and(|s| s != from) {
                return Err(Error::new("identity_changed", "控制连接源变化"));
            }
            self.source = Some(from);
            if value.count == 0 {
                return Err(Error::new("transport_closed", "控制连接已结束"));
            }
            if self.bytes.len() + value.count > MAX_FRAME + 16388 {
                return Err(Error::invalid("控制缓冲超限"));
            }
            self.bytes.extend_from_slice(&buffer[..value.count]);
        }
        let body = Zeroizing::new(self.bytes[..count].to_vec());
        let remainder = Zeroizing::new(self.bytes[count..].to_vec());
        self.bytes.fill(0);
        self.bytes.clear();
        self.bytes.extend_from_slice(&remainder);
        Ok(body)
    }
}
pub(crate) fn error(e: oreach_tunnel::Error) -> Error {
    Error::new(&e.code, &e.message)
}
