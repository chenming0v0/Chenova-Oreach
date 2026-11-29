// SPDX-License-Identifier: AGPL-3.0-or-later

use crate::crypto::random_bytes;
use crate::error::PairingError;
use crate::http::{get_pinned, get_plain, https_client};
use crate::identity::ClientIdentity;
use crate::pairing::PairedHost;
use crate::xml::{blocks, status_code, value};

pub const DEFAULT_HTTP_PORT: u16 = 47989;
pub const DEFAULT_HTTPS_PORT: u16 = 47984;
const UNIQUE_ID: &str = "0123456789ABCDEF";

/// 服务器信息（serverinfo）。
#[derive(Debug, Clone)]
pub struct ServerInfo {
    pub hostname: String,
    pub app_version: String,
    pub gfe_version: Option<String>,
    pub https_port: u16,
    pub pair_status: u32,
    pub current_game: u32,
    pub state: String,
    pub server_codec_mode_support: u32,
}

/// 应用列表项。
#[derive(Debug, Clone)]
pub struct AppEntry {
    pub id: u32,
    pub title: String,
    pub hdr_supported: bool,
}

/// 远端输入密钥（rikey/rikeyid）。
#[derive(Debug, Clone)]
pub struct RemoteInputKey {
    pub key: [u8; 16],
    pub iv: [u8; 16],
    pub id: u32,
}

impl RemoteInputKey {
    pub fn random() -> Self {
        let key = random_bytes();
        let id = u32::from_be_bytes(random_bytes());
        let mut iv = random_bytes();
        iv[..4].copy_from_slice(&id.to_be_bytes());
        Self { key, iv, id }
    }
}

/// 启动串流参数。
#[derive(Debug, Clone)]
pub struct LaunchOptions {
    pub app_id: u32,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bitrate_kbps: u32,
    pub hdr: bool,
    pub sops: bool,
    pub input_key: RemoteInputKey,
}

impl Default for LaunchOptions {
    fn default() -> Self {
        Self {
            app_id: 1,
            width: 1920,
            height: 1080,
            fps: 60,
            bitrate_kbps: 20000,
            hdr: false,
            sops: true,
            input_key: RemoteInputKey::random(),
        }
    }
}

/// 启动串流结果。
#[derive(Debug, Clone)]
pub struct LaunchResult {
    pub rtsp_url: String,
}

/// 未配对时的 HTTP serverinfo。
pub fn server_info_http(host: &str, http_port: u16) -> Result<ServerInfo, PairingError> {
    let xml = get_plain(
        host,
        http_port,
        "serverinfo",
        &format!("uniqueid={UNIQUE_ID}"),
    )?;
    parse_server_info(&xml)
}

/// 已配对后的 HTTPS API 客户端。
pub struct HttpApi {
    client: reqwest::blocking::Client,
    host: String,
    https_port: u16,
}

impl HttpApi {
    pub fn new(paired: &PairedHost, identity: &ClientIdentity) -> Result<Self, PairingError> {
        let client = https_client(identity, paired.server_cert_der()?)?;
        Ok(Self {
            client,
            host: paired.host.clone(),
            https_port: paired.https_port,
        })
    }

    fn get(&self, path: &str, extra: &str) -> Result<String, PairingError> {
        let query = if extra.is_empty() {
            format!("uniqueid={UNIQUE_ID}")
        } else {
            format!("uniqueid={UNIQUE_ID}&{extra}")
        };
        let xml = get_pinned(&self.client, &self.host, self.https_port, path, &query)?;
        if let Some(status) = status_code(&xml) {
            if status != 200 {
                return Err(PairingError::Status(status));
            }
        }
        Ok(xml)
    }

    pub fn server_info(&self) -> Result<ServerInfo, PairingError> {
        parse_server_info(&self.get("serverinfo", "")?)
    }

    pub fn app_list(&self) -> Result<Vec<AppEntry>, PairingError> {
        let xml = self.get("applist", "")?;
        Ok(blocks(&xml, "App")
            .into_iter()
            .filter_map(|block| {
                let id = value(block, "ID")?.trim().parse().ok()?;
                let title = value(block, "AppTitle")?;
                let hdr_supported = value(block, "IsHdrSupported")
                    .map(|flag| flag.trim() == "1")
                    .unwrap_or(false);
                Some(AppEntry {
                    id,
                    title,
                    hdr_supported,
                })
            })
            .collect())
    }

    pub fn launch(&self, options: &LaunchOptions) -> Result<LaunchResult, PairingError> {
        let mut query = format!(
            "appid={}&mode={}x{}x{}&additionalStates=1&sops={}&rikey={}&rikeyid={}&localAudioPlayMode=0&surroundAudioInfo=196610&remoteControllersBitmap=0&gcmap=0&gcpersist=0",
            options.app_id,
            options.width,
            options.height,
            options.fps,
            if options.sops { 1 } else { 0 },
            hex::encode(options.input_key.key),
            options.input_key.id
        );
        if options.hdr {
            query.push_str("&hdrMode=1&clientHdrCapVersion=0&clientHdrCapSupportedFlagsInUint32=0&clientHdrCapMetaDataId=NV_STATIC_METADATA_TYPE_1&clientHdrCapDisplayData=0x0x0x0x0x0x0x0x0x0x0");
        }
        let _ = options.bitrate_kbps;
        let xml = self.get("launch", &query)?;
        let rtsp_url = value(&xml, "sessionUrl0")
            .ok_or_else(|| PairingError::Protocol("launch 响应缺少 sessionUrl0".into()))?;
        Ok(LaunchResult { rtsp_url })
    }

    /// 结束当前会话。
    pub fn quit(&self) -> Result<(), PairingError> {
        self.get("cancel", "")?;
        Ok(())
    }
}

fn parse_server_info(xml: &str) -> Result<ServerInfo, PairingError> {
    if let Some(status) = status_code(xml) {
        if status != 200 {
            return Err(PairingError::Status(status));
        }
    }
    let app_version = value(xml, "appversion").unwrap_or_default();
    let https_port = value(xml, "HttpsPort")
        .and_then(|text| text.trim().parse().ok())
        .unwrap_or(DEFAULT_HTTPS_PORT);
    Ok(ServerInfo {
        hostname: value(xml, "hostname").unwrap_or_default(),
        app_version,
        gfe_version: value(xml, "GfeVersion"),
        https_port,
        pair_status: value(xml, "PairStatus")
            .and_then(|text| text.trim().parse().ok())
            .unwrap_or(0),
        current_game: value(xml, "currentgame")
            .and_then(|text| text.trim().parse().ok())
            .unwrap_or(0),
        state: value(xml, "state").unwrap_or_default(),
        server_codec_mode_support: value(xml, "ServerCodecModeSupport")
            .and_then(|text| text.trim().parse().ok())
            .unwrap_or(0),
    })
}

pub(crate) fn parse_major_version(version: &str) -> u32 {
    version
        .split('.')
        .next()
        .and_then(|segment| segment.parse().ok())
        .unwrap_or(7)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_serverinfo_sample() {
        let xml = r#"<root status_code="200"><hostname>DESKTOP</hostname><appversion>7.1.431.-1</appversion><GfeVersion>Sunshine</GfeVersion><HttpsPort>47984</HttpsPort><PairStatus>1</PairStatus><currentgame>0</currentgame><state>IDLE</state><ServerCodecModeSupport>0</ServerCodecModeSupport></root>"#;
        let info = parse_server_info(xml).unwrap();
        assert_eq!(info.hostname, "DESKTOP");
        assert_eq!(info.https_port, 47984);
        assert_eq!(info.pair_status, 1);
        assert_eq!(info.state, "IDLE");
        assert_eq!(parse_major_version(&info.app_version), 7);
    }

    #[test]
    fn parse_app_list_sample() {
        let xml = r#"<root status_code="200"><App><AppTitle>Desktop</AppTitle><ID>1</ID><IsHdrSupported>1</IsHdrSupported></App><App><AppTitle>Steam</AppTitle><ID>2</ID></App></root>"#;
        let apps: Vec<AppEntry> = blocks(xml, "App")
            .into_iter()
            .map(|block| AppEntry {
                id: value(block, "ID").unwrap().trim().parse().unwrap(),
                title: value(block, "AppTitle").unwrap(),
                hdr_supported: value(block, "IsHdrSupported")
                    .map(|flag| flag.trim() == "1")
                    .unwrap_or(false),
            })
            .collect();
        assert_eq!(apps.len(), 2);
        assert_eq!(apps[0].title, "Desktop");
        assert!(apps[0].hdr_supported);
        assert_eq!(apps[1].id, 2);
    }
}
