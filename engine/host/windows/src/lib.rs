// SPDX-License-Identifier: AGPL-3.0-only
#![cfg(windows)]
#[cfg(windows)]
mod audio;
mod config;
mod display;
mod error;
#[cfg(windows)]
mod native;
mod observation;
mod pairing;
#[cfg(windows)]
mod ports;
#[cfg(windows)]
mod process;
#[cfg(windows)]
mod worker;

pub use config::{HostPaths, SUNSHINE_REVISION};
pub use display::{enumerate_displays, HostDisplay};
use oreach_media_api::*;
#[cfg(windows)]
pub use worker::WindowsHost;

pub(crate) fn input_capabilities(enabled: bool) -> InputCapabilities {
    InputCapabilities {
        relative_mouse: enabled,
        absolute_mouse: enabled,
        mouse_buttons: enabled,
        scroll: enabled,
        raw_keyboard: enabled,
        text: enabled,
        touch: false,
        tap: false,
        drag: enabled,
        global_back: false,
        global_home: false,
        requires_accessibility: false,
    }
}
pub(crate) fn audio_capabilities() -> AudioCapabilities {
    AudioCapabilities {
        playback: false,
        system_capture: false,
        modes: vec![AudioMode::Muted],
        sample_rates: vec![],
    }
}
pub(crate) fn codec(implementation: &str) -> CodecCapability {
    CodecCapability {
        codec: VideoCodec::H264,
        max_width: 1280,
        max_height: 720,
        max_fps: 30,
        bit_depths: vec![8],
        hdr: false,
        hardware: false,
        implementation: implementation.into(),
    }
}
