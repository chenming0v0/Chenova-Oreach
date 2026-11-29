// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sunshine 进程生命周期管理。

use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::config::WEB_PORT;
use crate::error::SunshineError;

/// 进程状态快照。
#[derive(Debug, Clone)]
pub struct SunshineStatus {
    pub running: bool,
    pub web_port_open: bool,
    pub pid: Option<u32>,
}

/// 检查便携目录是否完整。
pub fn ensure_layout(root: &Path) -> Result<PathBuf, SunshineError> {
    let exe = root.join("sunshine.exe");
    if !exe.exists() {
        return Err(SunshineError::LayoutMissing(format!(
            "缺少 {}",
            exe.display()
        )));
    }
    let assets = root.join("assets");
    if !assets.is_dir() {
        return Err(SunshineError::LayoutMissing(format!(
            "缺少 {}",
            assets.display()
        )));
    }
    Ok(exe)
}

/// 隐藏窗口创建进程。
pub fn hidden_command(exe: &Path) -> Command {
    let mut command = Command::new(exe);
    command
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }
    command
}

/// 启动 Sunshine 主进程。
pub fn spawn_sunshine(root: &Path, config_file: &Path) -> Result<Child, SunshineError> {
    let exe = ensure_layout(root)?;
    // Sunshine 在 CREATE_NO_WINDOW 下无法完成 Web UI 初始化（实测卡在 shader 编译后），
    // 这里使用普通进程创建并静默重定向标准流。
    let mut command = Command::new(&exe);
    command
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    command.current_dir(root).arg(config_file);
    command
        .spawn()
        .map_err(|error| SunshineError::Process(format!("启动 sunshine.exe 失败: {error}")))
}

/// 停止进程树。
pub fn kill_tree(pid: u32) -> Result<(), SunshineError> {
    #[cfg(windows)]
    {
        let status = hidden_command(Path::new("taskkill"))
            .args(["/PID", &pid.to_string(), "/T", "/F"])
            .status()?;
        if !status.success() {
            return Err(SunshineError::Process(format!(
                "taskkill 退出码 {:?}",
                status.code()
            )));
        }
        Ok(())
    }
    #[cfg(not(windows))]
    {
        let _ = pid;
        Err(SunshineError::Process("仅支持 Windows".to_string()))
    }
}

/// 探测本机 TCP 端口是否可连接。
pub fn port_open(port: u16, timeout: Duration) -> bool {
    use std::net::{SocketAddr, TcpStream};
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    TcpStream::connect_timeout(&addr, timeout).is_ok()
}

/// 等待 Web 端口就绪。
pub fn wait_web_port(timeout: Duration) -> Result<(), SunshineError> {
    let deadline = Instant::now() + timeout;
    while Instant::now() < deadline {
        if port_open(WEB_PORT, Duration::from_millis(300)) {
            return Ok(());
        }
        std::thread::sleep(Duration::from_millis(500));
    }
    Err(SunshineError::PortTimeout(WEB_PORT))
}

/// 进程句柄包装，供上层持有。
pub struct SunshineProcess {
    child: Mutex<Option<Child>>,
}

impl Default for SunshineProcess {
    fn default() -> Self {
        Self::new()
    }
}

impl SunshineProcess {
    pub fn new() -> Self {
        Self {
            child: Mutex::new(None),
        }
    }

    pub fn set(&self, child: Child) {
        *self.child.lock().expect("sunshine 进程锁中毒") = Some(child);
    }

    pub fn status(&self) -> SunshineStatus {
        let mut guard = self.child.lock().expect("sunshine 进程锁中毒");
        let mut running = false;
        let mut pid = None;
        if let Some(child) = guard.as_mut() {
            pid = Some(child.id());
            running = matches!(child.try_wait(), Ok(None));
        }
        SunshineStatus {
            running,
            web_port_open: port_open(WEB_PORT, Duration::from_millis(200)),
            pid,
        }
    }

    pub fn stop(&self) -> Result<(), SunshineError> {
        let mut guard = self.child.lock().expect("sunshine 进程锁中毒");
        if let Some(mut child) = guard.take() {
            let pid = child.id();
            let _ = kill_tree(pid);
            let _ = child.wait();
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_layout_is_reported() {
        let temp = tempfile::tempdir().unwrap();
        let error = ensure_layout(temp.path()).unwrap_err();
        assert!(matches!(error, SunshineError::LayoutMissing(_)));
    }

    #[test]
    fn port_probe_detects_listener() {
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        assert!(port_open(port, Duration::from_millis(500)));
    }
}
