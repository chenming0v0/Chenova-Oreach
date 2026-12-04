// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_models.py 生成；修改字段表后重新生成。
use crate::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PermissionState {
    NotRequired,
    Granted,
    Required,
    Denied,
    Revoked,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PermissionCapability {
    pub name: String,
    pub state: PermissionState,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CodecCapability {
    pub codec: VideoCodec,
    pub max_width: u32,
    pub max_height: u32,
    pub max_fps: u32,
    pub bit_depths: Vec<u8>,
    pub hdr: bool,
    pub hardware: bool,
    pub implementation: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct InputCapabilities {
    pub relative_mouse: bool,
    pub absolute_mouse: bool,
    pub mouse_buttons: bool,
    pub scroll: bool,
    pub raw_keyboard: bool,
    pub text: bool,
    pub touch: bool,
    pub tap: bool,
    pub drag: bool,
    pub global_back: bool,
    pub global_home: bool,
    pub requires_accessibility: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AudioCapabilities {
    pub playback: bool,
    pub system_capture: bool,
    pub modes: Vec<AudioMode>,
    pub sample_rates: Vec<u32>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DisplayInfo {
    pub display_id: String,
    pub name: String,
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
    pub rotation_degrees: u32,
    pub scale_milli: u32,
    pub virtual_display: bool,
    pub input_mappable: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RoleCapabilities {
    pub compiled: bool,
    pub available: bool,
    #[serde(deserialize_with = "crate::validation::required_option")]
    pub reason: Option<MediaError>,
    pub permissions: Vec<PermissionCapability>,
    pub max_sessions: u32,
    pub codecs: Vec<CodecCapability>,
    pub input: InputCapabilities,
    pub audio: AudioCapabilities,
    pub displays: Vec<DisplayInfo>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaCapabilities {
    pub schema_version: SchemaVersion,
    pub host: RoleCapabilities,
    pub client: RoleCapabilities,
    pub routes: Vec<RouteKind>,
}
