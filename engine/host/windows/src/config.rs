// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    display::HostDisplay,
    error::{fail, io},
};
use base64::Engine;
use oreach_media_api::*;
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, OpenOptions},
    io::Write,
    path::{Path, PathBuf},
};

pub const SUNSHINE_REVISION: &str = "738edb646494753fed1a4e4155389ae8e6e11fba";

#[derive(Clone, Debug)]
pub struct HostPaths {
    pub sunshine: PathBuf,
    pub private_state: PathBuf,
}
impl HostPaths {
    /// install_root 与 app_data_root 必须由本机装配提供，不能从远端请求取路径。
    pub fn new(install_root: &Path, app_data_root: &Path) -> MediaResult<Self> {
        if !install_root.is_absolute() || !app_data_root.is_absolute() {
            return Err(fail(
                MediaErrorCode::InvalidInput,
                MediaStage::HostPrepare,
                "安装根与应用数据根必须为绝对路径",
            ));
        }
        Ok(Self {
            sunshine: install_root.join("resources/media/sunshine/sunshine.exe"),
            private_state: app_data_root.join("media/host-windows"),
        })
    }
    pub(crate) fn integration(&self) -> MediaResult<u64> {
        self.validate()?;
        let raw = fs::read(
            self.sunshine
                .parent()
                .unwrap()
                .join("oreach-host-build.json"),
        )
        .map_err(|e| io(MediaStage::HostPrepare, "读取受控构建版本失败", e))?;
        let value: serde_json::Value = serde_json::from_slice(&raw).map_err(|_| {
            fail(
                MediaErrorCode::InvalidInput,
                MediaStage::HostPrepare,
                "构建标记损坏",
            )
        })?;
        Ok(value["integration"].as_u64().unwrap_or(0))
    }
    pub(crate) fn validate(&self) -> MediaResult<()> {
        for path in [&self.sunshine, &self.private_state] {
            config_path(path)?;
        }
        let root = self.sunshine.parent().unwrap();
        if !self.sunshine.is_file() || !root.join("assets").is_dir() {
            return Err(fail(
                MediaErrorCode::Io,
                MediaStage::HostPrepare,
                "随包 Sunshine 或 assets 缺失",
            ));
        }
        let marker = fs::read_to_string(root.join("oreach-host-build.json"))
            .map_err(|e| io(MediaStage::HostPrepare, "缺少受控 Sunshine 构建标记", e))?;
        let value: serde_json::Value = serde_json::from_str(&marker).map_err(|_| {
            fail(
                MediaErrorCode::InvalidInput,
                MediaStage::HostPrepare,
                "Sunshine 构建标记损坏",
            )
        })?;
        if value["revision"] != SUNSHINE_REVISION
            || value["integration"] != 3
            || value["session_certificate"] != true
        {
            return Err(fail(
                MediaErrorCode::Unsupported,
                MediaStage::HostPrepare,
                "Sunshine revision 或 host 接缝不匹配",
            ));
        }
        Ok(())
    }
}
fn config_path(path: &Path) -> MediaResult<String> {
    let text = path.to_str().ok_or_else(|| {
        fail(
            MediaErrorCode::InvalidInput,
            MediaStage::HostPrepare,
            "路径必须能表示为 Unicode",
        )
    })?;
    // Sunshine 配置使用 # 注释且命令行把 = 识别成覆盖项；空格及中文正常支持。
    if !path.is_absolute() || text.contains(['\r', '\n', '\0', '#', '=', '"']) {
        return Err(fail(
            MediaErrorCode::InvalidInput,
            MediaStage::HostPrepare,
            "路径包含 Sunshine 不支持的配置分隔符",
        ));
    }
    Ok(text.replace('\\', "/"))
}

pub(crate) struct PrivateConfig {
    pub file: PathBuf,
    pub certificate: PathBuf,
    pub private: PathBuf,
    /// 本配置让 Sunshine 绑定的协商端口；停止时据此确认端口已释放。
    pub endpoint: LocalGameStreamEndpoint,
    _lock: File,
}
#[cfg(windows)]
impl PrivateConfig {
    pub fn create(
        paths: &HostPaths,
        endpoint: &LocalGameStreamEndpoint,
        display: &HostDisplay,
        input: bool,
        audio: AudioMode,
    ) -> MediaResult<Self> {
        use std::os::windows::fs::OpenOptionsExt;
        paths.validate()?;
        crate::native::private_directory(&paths.private_state)?;
        let lock = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .share_mode(0)
            .open(paths.private_state.join("owner.lock"))
            .map_err(|e| io(MediaStage::HostPrepare, "此应用的 host 状态目录已占用", e))?;
        let root = &paths.private_state;
        clear_client(root)?;
        let file = root.join("sunshine.conf");
        let certificate = root.join("host-cert.pem");
        let state = root.join("sunshine-state.json");
        let apps = root.join("apps.json");
        let credentials = root.join("web-credentials.json");
        write_private(
            &apps,
            br#"{"env":{},"apps":[{"name":"Desktop","image-path":"desktop.png"}]}"#,
        )?;
        // 凭据由上游使用随机密码生成；口令从不进入命令行或应用日志。
        // 省略 encoder 使用上游自动探测；sw_* 仅在实际选中软件回退时生效。
        let config = format!(concat!(
            "sunshine_name = Oreach\nbind_address = 127.0.0.1\naddress_family = ipv4\nport = {}\n",
            "upnp = disabled\norigin_web_ui_allowed = pc\nsystem_tray = disabled\nmin_log_level = info\n",
            "lan_encryption_mode = 2\nwan_encryption_mode = 2\n",
            "file_state = {}\ncert = {}\npkey = {}\ncredentials_file = {}\nfile_apps = {}\nlog_path = {}\n",
            "capture = ddx\noutput_name = {}\nhevc_mode = 1\nav1_mode = 1\n",
            "sw_preset = ultrafast\nsw_tune = zerolatency\nmax_stream_resolution = 1280x720\n",
            "dd_configuration_option = disabled\nstream_audio = {}\ninstall_steam_audio_drivers = disabled\n",
            "mouse = {}\nkeyboard = {}\ncontroller = disabled\nnative_pen_touch = disabled\n",
            "nvenc_opengl_vulkan_on_dxgi = disabled\nnvenc_latency_over_power = disabled\n"
        ), endpoint.base_port, config_path(&state)?, config_path(&certificate)?, config_path(&root.join("host-key.pem"))?,
        config_path(&credentials)?, config_path(&apps)?, config_path(&root.join("sunshine-private.log"))?, display.output,
        if audio == AudioMode::Muted { "disabled" } else { "enabled" },
        if input { "enabled" } else { "disabled" }, if input { "enabled" } else { "disabled" });
        write_private(&file, config.as_bytes())?;
        Ok(Self {
            file,
            certificate,
            private: root.clone(),
            endpoint: endpoint.clone(),
            _lock: lock,
        })
    }
    pub fn fingerprint(&self) -> MediaResult<String> {
        let pem = fs::read_to_string(&self.certificate)
            .map_err(|e| io(MediaStage::HostPrepare, "读取 host 证书失败", e))?;
        let body = pem
            .split_once("-----BEGIN CERTIFICATE-----")
            .and_then(|(_, rest)| rest.split_once("-----END CERTIFICATE-----"))
            .map(|(body, _)| {
                body.chars()
                    .filter(|c| !c.is_whitespace())
                    .collect::<String>()
            })
            .ok_or_else(|| {
                fail(
                    MediaErrorCode::NativeFailure,
                    MediaStage::HostPrepare,
                    "Sunshine 证书格式错误",
                )
            })?;
        let der = base64::engine::general_purpose::STANDARD
            .decode(body)
            .map_err(|_| {
                fail(
                    MediaErrorCode::NativeFailure,
                    MediaStage::HostPrepare,
                    "Sunshine 证书解码失败",
                )
            })?;
        Ok(format!("{:x}", Sha256::digest(der)))
    }
    pub fn authorize_client(&self, pem: &str) -> MediaResult<()> {
        write_private(
            &self.private.join("oreach-session-client.pem"),
            pem.as_bytes(),
        )
    }
    pub fn clear_client(&self) -> MediaResult<()> {
        clear_client(&self.private)
    }
    pub fn clear_temporary(&self) -> MediaResult<()> {
        for name in [
            "oreach-session-client.pem",
            "sunshine.conf",
            "apps.json",
            "sunshine-private.log",
            "oreach-stream-control.json",
            "oreach-stream-events.jsonl",
            "oreach-stream-stdout.log",
        ] {
            match fs::remove_file(self.private.join(name)) {
                Ok(()) => (),
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => (),
                Err(error) => return Err(io(MediaStage::Stop, "清理 host 临时文件失败", error)),
            }
        }
        Ok(())
    }
}
fn clear_client(root: &Path) -> MediaResult<()> {
    match fs::remove_file(root.join("oreach-session-client.pem")) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(io(MediaStage::Authorization, "清理前次会话证书失败", e)),
    }
}
fn write_private(path: &Path, bytes: &[u8]) -> MediaResult<()> {
    let mut file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .write(true)
        .open(path)
        .map_err(|e| io(MediaStage::HostPrepare, "写入 host 私有配置失败", e))?;
    file.write_all(bytes)
        .and_then(|_| file.sync_all())
        .map_err(|e| io(MediaStage::HostPrepare, "持久化 host 配置失败", e))
}
