// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_models.py 生成；修改字段表后重新生成。
use crate::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ButtonAction {
    Down,
    Up,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MouseButton {
    Left,
    Middle,
    Right,
    X1,
    X2,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TouchAction {
    Down,
    Up,
    Move,
    Cancel,
    CancelAll,
    Hover,
    HoverLeave,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum InputEvent {
    MouseRelative {
        dx: i16,
        dy: i16,
    },
    MouseAbsolute {
        x: f32,
        y: f32,
        reference_width: u16,
        reference_height: u16,
    },
    MouseVirtual {
        x: f32,
        y: f32,
        reference_width: u16,
        reference_height: u16,
    },
    MouseButton {
        button: MouseButton,
        action: ButtonAction,
    },
    Wheel {
        horizontal: i16,
        vertical: i16,
    },
    Key {
        virtual_key: u16,
        action: ButtonAction,
        modifiers: u8,
        extended: bool,
        non_normalized: bool,
    },
    Utf8Text {
        text: String,
    },
    Touch {
        action: TouchAction,
        pointer_id: u32,
        x: f32,
        y: f32,
        pressure: f32,
        contact_major: f32,
        contact_minor: f32,
        #[serde(deserialize_with = "crate::validation::required_option")]
        rotation_degrees: Option<u16>,
    },
    ReleaseAll {},
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct InputBatchRequest {
    pub schema_version: SchemaVersion,
    pub media_id: MediaSessionId,
    pub generation: Generation,
    pub events: Vec<InputEvent>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct InputAccepted {
    pub schema_version: SchemaVersion,
    pub accepted_count: u32,
}
