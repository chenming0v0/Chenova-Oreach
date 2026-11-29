// SPDX-License-Identifier: AGPL-3.0-or-later

//! 宿主核心进程生命周期管理。

use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::config::WEB_PORT;
use crate::error::SunshineError;

/// 宿主核心可执行文件名。
pub const HOST_EXE: &str = "mofo-host-core.exe";
/// 兼容旧命名的可执行文件。
pub const LEGACY_EXE: &str = "sunshine.exe";

/// 进程状态快照。
#[derive(Debug, Clone)]
pub struct SunshineStatus {
    pub running: bool,
    pub web_port_open: bool,
    pub pid: Option<u32>,
}

/// 检查便携目录是否完整。
pub fn ensure_layout(root: &Path) -> Result<PathBuf, SunshineError> {
    let exe = [root.join(HOST_EXE), root.join(LEGACY_EXE)]
        .into_iter()
        .find(|path| path.exists())
        .ok_or_else(|| {
            SunshineError::LayoutMissing(format!("缺少宿主核心可执行文件（{}）", root.display()))
        })?;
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

/// 通过 PowerShell 的 Start-Process 以隐藏窗口启动宿主核心，并返回 PID。
#[cfg(windows)]
fn spawn_hidden(root: &Path, exe: &Path, config_file: &Path) -> Result<u32, SunshineError> {
    let quote = |path: &Path| path.to_string_lossy().replace('\'', "''");
    let script = format!(
        "$p = Start-Process -FilePath '{}' -ArgumentList '\"{}\"' -WorkingDirectory '{}' -WindowStyle Hidden -PassThru; $p.Id",
        quote(exe),
        quote(config_file),
        quote(root),
    );
    let mut command = Command::new("powershell");
    command
        .args(["-NoProfile", "-NonInteractive", "-Command", &script])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }
    let output = command
        .output()
        .map_err(|error| SunshineError::Process(format!("启动宿主核心失败: {error}")))?;
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(SunshineError::Process(format!(
            "启动宿主核心失败: {}",
            stderr.trim()
        )));
    }
    let text = String::from_utf8_lossy(&output.stdout);
    text.lines()
        .rev()
        .find_map(|line| line.trim().parse::<u32>().ok())
        .ok_or_else(|| SunshineError::Process("未能获取宿主核心 PID".to_string()))
}

/// 启动宿主核心主进程。
pub fn spawn_sunshine(root: &Path, config_file: &Path) -> Result<u32, SunshineError> {
    let exe = ensure_layout(root)?;
    #[cfg(windows)]
    {
        spawn_hidden(root, &exe, config_file)
    }
    #[cfg(not(windows))]
    {
        let _ = (root, exe, config_file);
        Err(SunshineError::Process("仅支持 Windows".to_string()))
    }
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
    pid: Mutex<Option<u32>>,
}

impl Default for SunshineProcess {
    fn default() -> Self {
        Self::new()
    }
}

impl SunshineProcess {
    pub fn new() -> Self {
        Self {
            pid: Mutex::new(None),
        }
    }

    pub fn set(&self, pid: u32) {
        *self.pid.lock().expect("宿主核心进程锁中毒") = Some(pid);
    }

    pub fn status(&self) -> SunshineStatus {
        let guard = self.pid.lock().expect("宿主核心进程锁中毒");
        let pid = *guard;
        let running = pid.map(process_alive).unwrap_or(false);
        SunshineStatus {
            running,
            web_port_open: port_open(WEB_PORT, Duration::from_millis(200)),
            pid,
        }
    }

    pub fn stop(&self) -> Result<(), SunshineError> {
        let mut guard = self.pid.lock().expect("宿主核心进程锁中毒");
        if let Some(pid) = guard.take() {
            let _ = kill_tree(pid);
        }
        Ok(())
    }
}

/// 探测 PID 是否仍存活（tasklist 输出包含 PID 即可）。
#[cfg(windows)]
pub fn process_alive(pid: u32) -> bool {
    let mut command = Command::new("tasklist");
    command
        .args(["/FI", &format!("PID eq {pid}"), "/NH"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }
    command
        .output()
        .map(|output| String::from_utf8_lossy(&output.stdout).contains(&pid.to_string()))
        .unwrap_or(false)
}

#[cfg(not(windows))]
pub fn process_alive(_pid: u32) -> bool {
    false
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
