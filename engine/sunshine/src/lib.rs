// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sunshine 被控端管理：便携版定位、配置、进程生命周期与配对 PIN 读取。

pub mod api;
pub mod config;
pub mod error;
pub mod process;

use std::path::{Path, PathBuf};
use std::sync::Mutex;

pub use api::PendingPairing;
pub use config::{SunshinePaths, DEFAULT_HTTP_PORT, WEB_PORT};
pub use error::SunshineError;
pub use process::SunshineStatus;

/// Sunshine 便携宿主管家。
pub struct SunshineHost {
    root: PathBuf,
    credentials: Mutex<Option<(String, String)>>,
    process: process::SunshineProcess,
}

impl SunshineHost {
    /// 创建管家；`root` 指向包含 sunshine.exe 的便携目录。
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self {
            root: root.into(),
            credentials: Mutex::new(None),
            process: process::SunshineProcess::new(),
        }
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    pub fn paths(&self) -> SunshinePaths {
        SunshinePaths::new(&self.root)
    }

    /// 校验便携目录完整性。
    pub fn ensure_layout(&self) -> Result<PathBuf, SunshineError> {
        process::ensure_layout(&self.root)
    }

    /// 设置 Web 管理凭据（调用 `sunshine.exe --creds`）。
    pub fn set_credentials(&self, username: &str, password: &str) -> Result<(), SunshineError> {
        let exe = self.ensure_layout()?;
        let config_file = self.paths().config_file;
        let status = process::hidden_command(&exe)
            .current_dir(&self.root)
            .arg(config_file)
            .arg("--creds")
            .arg(username)
            .arg(password)
            .status()
            .map_err(|error| SunshineError::Process(format!("设置凭据失败: {error}")))?;
        if !status.success() {
            return Err(SunshineError::Process(format!(
                "sunshine --creds 退出码 {:?}",
                status.code()
            )));
        }
        *self.credentials.lock().expect("凭据锁中毒") =
            Some((username.to_string(), password.to_string()));
        Ok(())
    }

    /// 合并写入配置。
    pub fn write_config(&self, port: u16) -> Result<PathBuf, SunshineError> {
        config::write_config(&self.root, port)
    }

    /// 启动 Sunshine。
    pub fn start(&self) -> Result<(), SunshineError> {
        let config_file = self.paths().config_file;
        if !config_file.exists() {
            self.write_config(DEFAULT_HTTP_PORT)?;
        }
        let child = process::spawn_sunshine(&self.root, &config_file)?;
        self.process.set(child);
        process::wait_web_port(std::time::Duration::from_secs(40))
    }

    /// 停止 Sunshine 进程树。
    pub fn stop(&self) -> Result<(), SunshineError> {
        self.process.stop()
    }

    /// 进程与端口状态。
    pub fn status(&self) -> SunshineStatus {
        self.process.status()
    }

    /// 查询待批准配对列表（需要先设置凭据）。
    pub async fn pending_pairings(&self) -> Result<Vec<PendingPairing>, SunshineError> {
        let (user, pass) = self
            .credentials
            .lock()
            .expect("凭据锁中毒")
            .clone()
            .ok_or(SunshineError::CredentialsMissing)?;
        api::pending_pairings(&user, &pass).await
    }

    /// 批准一个配对请求。
    pub async fn approve_pairing(
        &self,
        pairing_id: &str,
        pin: &str,
        name: &str,
    ) -> Result<bool, SunshineError> {
        let (user, pass) = self
            .credentials
            .lock()
            .expect("凭据锁中毒")
            .clone()
            .ok_or(SunshineError::CredentialsMissing)?;
        api::approve_pairing(&user, &pass, pairing_id, pin, name).await
    }
}

impl Drop for SunshineHost {
    fn drop(&mut self) {
        // 只结束由本管家启动的子进程；外部已在运行的 Sunshine 不受影响。
        let _ = self.process.stop();
    }
}
