// SPDX-License-Identifier: AGPL-3.0-or-later

//! 引擎对象：KMP 侧唯一句柄。
//!
//! M1 只提供生命周期与设备发现骨架；真实连接/托管在 M2 由 Ornova 会话层接入。

use std::collections::HashMap;
use std::sync::{Arc, OnceLock};

use mofo_mini_backend::MiniBackend;
use parking_lot::Mutex;
use tokio::runtime::Runtime;

use crate::error::EngineError;
use crate::types::{DeviceInfo, EngineConfig, EngineStatus};

struct EngineInner {
    config: Option<EngineConfig>,
    backend: Option<Arc<MiniBackend>>,
    status: EngineStatus,
    sessions: HashMap<String, String>,
}

/// 引擎主对象，Kotlin 侧通过 UniFFI 生成绑定持有。
#[derive(uniffi::Object)]
pub struct MofoEngine {
    inner: Mutex<EngineInner>,
    /// 引擎自持的异步运行时；UniFFI 从 Kotlin 同步调用时没有外部 runtime。
    runtime: OnceLock<Runtime>,
}

#[uniffi::export]
impl MofoEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(EngineInner {
                config: None,
                backend: None,
                status: EngineStatus::Idle,
                sessions: HashMap::new(),
            }),
            runtime: OnceLock::new(),
        })
    }

    /// 初始化引擎。设备身份密钥在 M2 接入 Ornova 后由密钥库生成/加载。
    pub fn init(&self, config: EngineConfig) -> Result<(), EngineError> {
        let mut inner = self.inner.lock();
        if inner.config.is_some() {
            return Err(EngineError::AlreadyInitialized);
        }
        // TODO(M2): 绑定 Ornova 身份密钥后，用真实指纹替换空串。
        let backend = MiniBackend::new(config.device_name.clone(), String::new(), 47833);
        inner.backend = Some(backend);
        inner.config = Some(config);
        inner.status = EngineStatus::Idle;
        Ok(())
    }

    /// 启动局域网发现（UDP 47832 广播）。
    pub fn start_discovery(&self) -> Result<(), EngineError> {
        let backend = self
            .inner
            .lock()
            .backend
            .clone()
            .ok_or(EngineError::NotInitialized)?;
        self.runtime()?.spawn(async move {
            if let Err(error) = backend.start_beacon().await {
                eprintln!("beacon 启动失败: {error}");
            }
        });
        self.inner.lock().status = EngineStatus::Discovering;
        Ok(())
    }

    /// 作为被控端启动监听（M2 接入 Sunshine 采集编码管线）。
    pub fn start_host(&self) -> Result<(), EngineError> {
        self.ensure_initialized()?;
        Err(EngineError::NotImplemented(
            "被控端管线在 M2 接入".to_string(),
        ))
    }

    /// 连接指定设备，返回会话 ID（M2 接入 Ornova 握手与 Moonlight 管线）。
    pub fn connect(&self, fingerprint: String) -> Result<String, EngineError> {
        self.ensure_initialized()?;
        let exists = self
            .inner
            .lock()
            .backend
            .as_ref()
            .map(|backend| backend.contains(&fingerprint))
            .unwrap_or(false);
        if !exists {
            return Err(EngineError::SessionNotFound(fingerprint));
        }
        Err(EngineError::NotImplemented(
            "会话握手在 M2 接入".to_string(),
        ))
    }

    /// 断开会话。
    pub fn disconnect(&self, session_id: String) -> Result<(), EngineError> {
        let mut inner = self.inner.lock();
        inner
            .sessions
            .remove(&session_id)
            .map(|_| ())
            .ok_or(EngineError::SessionNotFound(session_id))
    }

    /// 当前发现的局域网设备。
    pub fn get_devices(&self) -> Result<Vec<DeviceInfo>, EngineError> {
        let backend = self
            .inner
            .lock()
            .backend
            .clone()
            .ok_or(EngineError::NotInitialized)?;
        Ok(backend
            .devices()
            .into_iter()
            .map(|device| DeviceInfo {
                fingerprint: device.fingerprint,
                name: device.name,
                source: "lan-beacon".to_string(),
            })
            .collect())
    }

    /// 当前状态快照。
    pub fn status(&self) -> EngineStatus {
        self.inner.lock().status.clone()
    }
}

impl MofoEngine {
    /// 获取（必要时创建）引擎自持的 tokio 运行时。
    fn runtime(&self) -> Result<&Runtime, EngineError> {
        if let Some(runtime) = self.runtime.get() {
            return Ok(runtime);
        }
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .thread_name("mofo-engine")
            .enable_all()
            .build()
            .map_err(|error| EngineError::Io(format!("创建 tokio 运行时失败: {error}")))?;
        let _ = self.runtime.set(runtime);
        self.runtime
            .get()
            .ok_or_else(|| EngineError::Io("tokio 运行时初始化失败".to_string()))
    }

    fn ensure_initialized(&self) -> Result<(), EngineError> {
        if self.inner.lock().config.is_some() {
            Ok(())
        } else {
            Err(EngineError::NotInitialized)
        }
    }
}

impl Drop for MofoEngine {
    fn drop(&mut self) {
        if let Some(backend) = self.inner.get_mut().backend.take() {
            backend.stop_beacon();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_config() -> EngineConfig {
        EngineConfig {
            device_name: "测试设备".to_string(),
            backend_url: None,
            tailscale_auth_key: None,
        }
    }

    /// 没有外部 tokio runtime 的普通线程（等价 UniFFI 调用路径）也能启动发现。
    #[test]
    fn start_discovery_does_not_require_external_runtime() {
        let engine = MofoEngine::new();
        engine.init(test_config()).unwrap();
        let result = std::thread::spawn(move || engine.start_discovery())
            .join()
            .unwrap();
        assert!(result.is_ok());
    }
}
