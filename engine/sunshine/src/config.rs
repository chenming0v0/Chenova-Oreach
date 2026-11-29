// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sunshine 配置文件的读取、合并与写入。

use std::fs;
use std::path::{Path, PathBuf};

use crate::error::SunshineError;

/// 默认 GameStream 信令端口。
pub const DEFAULT_HTTP_PORT: u16 = 47989;
/// Sunshine Web 管理端口（HTTPS）。
pub const WEB_PORT: u16 = 47990;

/// 便携目录内的配置路径集合。
#[derive(Debug, Clone)]
pub struct SunshinePaths {
    pub root: PathBuf,
    pub config_dir: PathBuf,
    pub config_file: PathBuf,
    pub apps_file: PathBuf,
}

impl SunshinePaths {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        let root = root.into();
        let config_dir = root.join("config");
        Self {
            config_file: config_dir.join("sunshine.conf"),
            apps_file: config_dir.join("apps.json"),
            config_dir,
            root,
        }
    }
}

fn forward_slashes(path: &Path) -> String {
    path.to_string_lossy().replace('\\', "/")
}

/// MoFo 宿主核心的状态/日志目录（不写第三方品牌目录）。
pub fn state_dir() -> PathBuf {
    std::env::var_os("LOCALAPPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir)
        .join("MoFo")
        .join("host-core")
}

/// 合并写入配置：保留已有未知项，覆盖受管键。
pub fn merge_config(existing: &str, port: u16, state_file: &Path, log_file: &Path) -> String {
    let managed = [
        ("port", port.to_string()),
        ("address", "127.0.0.1".to_string()),
        ("origin_web_ui_allowed", "pc".to_string()),
        ("system_tray", "false".to_string()),
        ("file_state", forward_slashes(state_file)),
        ("log_path", forward_slashes(log_file)),
    ];
    let mut output: Vec<String> = Vec::new();
    let mut seen = [false; 6];

    for raw_line in existing.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            output.push(raw_line.to_string());
            continue;
        }
        let key = line
            .split_once('=')
            .map(|(key, _)| key.trim().to_ascii_lowercase());
        match key.as_deref() {
            Some("port") => {
                output.push(format!("port = {port}"));
                seen[0] = true;
            }
            Some("address") => {
                output.push("address = 127.0.0.1".to_string());
                seen[1] = true;
            }
            Some("origin_web_ui_allowed") => {
                output.push("origin_web_ui_allowed = pc".to_string());
                seen[2] = true;
            }
            Some("system_tray") => {
                output.push("system_tray = false".to_string());
                seen[3] = true;
            }
            Some("file_state") => {
                output.push(format!("file_state = {}", forward_slashes(state_file)));
                seen[4] = true;
            }
            Some("log_path") => {
                output.push(format!("log_path = {}", forward_slashes(log_file)));
                seen[5] = true;
            }
            _ => output.push(raw_line.to_string()),
        }
    }

    for (index, (key, value)) in managed.iter().enumerate() {
        if !seen[index] {
            output.push(format!("{key} = {value}"));
        }
    }

    let mut text = output.join("\n");
    text.push('\n');
    text
}

/// 写入配置并补齐 apps.json。
pub fn write_config(root: &Path, port: u16) -> Result<PathBuf, SunshineError> {
    let paths = SunshinePaths::new(root);
    fs::create_dir_all(&paths.config_dir)?;
    let state_root = state_dir();
    fs::create_dir_all(&state_root)?;
    let state_file = state_root.join("state.json");
    let log_file = state_root.join("host-core.log");

    let existing = fs::read_to_string(&paths.config_file).unwrap_or_default();
    fs::write(
        &paths.config_file,
        merge_config(&existing, port, &state_file, &log_file),
    )?;

    if !paths.apps_file.exists() {
        let source = paths.root.join("assets").join("apps.json");
        if source.exists() {
            fs::copy(&source, &paths.apps_file)?;
        } else {
            fs::write(&paths.apps_file, "{\n  \"env\": {},\n  \"apps\": []\n}\n")?;
        }
    }

    Ok(paths.config_file)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn merge_keeps_unknown_keys_and_overrides_managed() {
        let existing = "# 注释\nport = 1234\nencoder = nvenc\naddress = 127.0.0.1\n";
        let merged = merge_config(
            existing,
            47989,
            Path::new("C:/state/state.json"),
            Path::new("C:/state/host-core.log"),
        );
        assert!(merged.contains("port = 47989"));
        assert!(merged.contains("encoder = nvenc"));
        assert!(merged.contains("address = 127.0.0.1"));
        assert!(merged.contains("origin_web_ui_allowed = pc"));
        assert!(merged.contains("system_tray = false"));
        assert!(merged.contains("file_state = C:/state/state.json"));
        assert!(merged.contains("log_path = C:/state/host-core.log"));
    }

    #[test]
    fn merge_appends_missing_keys() {
        let merged = merge_config(
            "",
            48000,
            Path::new("C:/state/state.json"),
            Path::new("C:/state/host-core.log"),
        );
        assert!(merged.contains("port = 48000"));
        assert!(merged.contains("address = 127.0.0.1"));
        assert!(merged.contains("system_tray = false"));
    }

    #[test]
    fn write_config_creates_apps_json() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        std::fs::create_dir_all(root.join("assets")).unwrap();
        std::fs::write(root.join("assets").join("apps.json"), "{\"apps\":[]}").unwrap();

        let path = write_config(root, DEFAULT_HTTP_PORT).unwrap();
        assert!(path.exists());
        assert!(root.join("config").join("apps.json").exists());
        let text = std::fs::read_to_string(path).unwrap();
        assert!(text.contains("port = 47989"));
    }
}
