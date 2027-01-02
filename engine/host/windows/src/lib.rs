// SPDX-License-Identifier: AGPL-3.0-only
#![cfg(windows)]
#[cfg(windows)]
mod audio;
mod config;
mod diagnostics;
mod display;
mod encoder;
mod error;
#[cfg(windows)]
mod native;
mod observation;
mod output_summary;
mod pairing;
#[cfg(windows)]
mod ports;
#[cfg(windows)]
mod process;
mod stream_change;
mod stream_modes;
#[cfg(windows)]
mod worker;

pub use config::{HostPaths, SUNSHINE_REVISION};
pub use display::{enumerate_displays, set_virtual_display_id, HostDisplay};
mod display_switch;
pub use display_switch::SuperScreenController;
use oreach_media_api::*;
#[cfg(windows)]
pub use worker::WindowsHost;

pub(crate) fn input_capabilities(enabled: bool) -> InputCapabilities {
    let touch = enabled && native::supports_native_touch();
    InputCapabilities {
        relative_mouse: enabled,
        absolute_mouse: enabled,
        mouse_buttons: enabled,
        scroll: enabled,
        raw_keyboard: enabled,
        text: enabled,
        touch,
        tap: touch,
        drag: enabled,
        global_back: false,
        global_home: false,
        requires_accessibility: false,
    }
}
pub(crate) fn audio_capabilities() -> AudioCapabilities {
    audio::probe().unwrap_or_else(|_| audio::muted_capabilities())
}
pub(crate) fn codecs(encoder: &encoder::SelectedEncoder) -> Vec<CodecCapability> {
    // HEVC/AV1 are advertised only for known hardware backends; SDR 8-bit is the sole mode.
    if encoder.codec() != VideoCodec::H264 && encoder.hardware() != Some(true) {
        return Vec::new();
    }
    encoder
        .modes
        .iter()
        .map(|&(max_width, max_height, max_fps)| CodecCapability {
            codec: encoder.codec(),
            max_width,
            max_height,
            max_fps,
            bit_depths: vec![8],
            hdr: false,
            // 冻结接口只有 bool；未知后端不宣称硬编，诊断中保留 None。
            hardware: encoder.hardware().unwrap_or(false),
            implementation: encoder.implementation().into(),
        })
        .collect()
}
