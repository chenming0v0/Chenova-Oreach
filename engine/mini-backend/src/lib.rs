// SPDX-License-Identifier: AGPL-3.0-or-later

//! 内嵌简易后端：无服务器局域网发现。
//!
//! 发现走 UDP 47832 广播（DECISIONS §4），beacon 报文使用 Ornova 协议头
//! 与 0x08/0x09 类型；拿到对端地址后直接进入 Ornova 会话握手第 4 步。

pub mod beacon;
pub mod session;

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::Arc;
use std::time::Instant;

use ornova::codec::Packet;
use ornova::types::{MsgType, PacketHeader};
use parking_lot::{Mutex, RwLock};
use thiserror::Error;
use tokio::task::JoinHandle;

pub use beacon::{BeaconPayload, BEACON_PORT};

/// mini 后端错误。
#[derive(Debug, Error)]
pub enum MiniBackendError {
    #[error("beacon 启动失败: {0}")]
    Beacon(String),
}

/// 局域网设备表条目。
#[derive(Debug, Clone)]
pub struct DeviceEntry {
    pub fingerprint: String,
    pub name: String,
    pub session_port: u16,
    pub addr: SocketAddr,
    pub last_seen: Instant,
}

/// 内嵌后端：维护本机身份、设备表与 beacon 任务。
pub struct MiniBackend {
    local_name: RwLock<String>,
    local_fp: String,
    session_port: u16,
    seq: AtomicU32,
    devices: RwLock<HashMap<String, DeviceEntry>>,
    beacon_task: Mutex<Option<JoinHandle<()>>>,
}

impl MiniBackend {
    pub fn new(
        local_name: impl Into<String>,
        local_fp: impl Into<String>,
        session_port: u16,
    ) -> Arc<Self> {
        Arc::new(Self {
            local_name: RwLock::new(local_name.into()),
            local_fp: local_fp.into(),
            session_port,
            seq: AtomicU32::new(1),
            devices: RwLock::new(HashMap::new()),
            beacon_task: Mutex::new(None),
        })
    }

    /// 启动 beacon 收发循环（幂等）。
    pub async fn start_beacon(self: &Arc<Self>) -> Result<(), MiniBackendError> {
        if self.beacon_task.lock().is_some() {
            return Ok(());
        }
        let service = beacon::BeaconService::bind(Arc::clone(self))
            .await
            .map_err(|error| MiniBackendError::Beacon(error.to_string()))?;
        *self.beacon_task.lock() = Some(tokio::spawn(service.run()));
        Ok(())
    }

    /// 停止 beacon 循环。
    pub fn stop_beacon(&self) {
        if let Some(task) = self.beacon_task.lock().take() {
            task.abort();
        }
    }

    /// 更新本机设备名（后续 beacon 立即生效）。
    pub fn set_local_name(&self, name: impl Into<String>) {
        *self.local_name.write() = name.into();
    }

    /// 当前设备表按设备名排序返回。
    pub fn devices(&self) -> Vec<DeviceEntry> {
        let mut devices: Vec<DeviceEntry> = self.devices.read().values().cloned().collect();
        devices.sort_by(|left, right| left.name.cmp(&right.name));
        devices
    }

    pub fn contains(&self, fingerprint: &str) -> bool {
        self.devices.read().contains_key(fingerprint)
    }

    pub fn upsert(&self, entry: DeviceEntry) {
        self.devices
            .write()
            .insert(entry.fingerprint.clone(), entry);
    }

    /// 构造 beacon / ACK 报文（协议头 + JSON 载荷）。
    pub fn packet(&self, msg_type: MsgType) -> Vec<u8> {
        let payload = serde_json::to_vec(&self.payload()).unwrap_or_default();
        let header = PacketHeader {
            version: 0,
            msg_type,
            payload_len: payload.len() as u16,
            seq: self.seq.fetch_add(1, Ordering::Relaxed),
        };
        Packet { header, payload }.to_bytes()
    }

    fn payload(&self) -> BeaconPayload {
        BeaconPayload {
            name: self.local_name.read().clone(),
            fingerprint: self.local_fp.clone(),
            port: self.session_port,
        }
    }
}
