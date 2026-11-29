// SPDX-License-Identifier: GPL-3.0-or-later

//! 手写 moonlight-common-c FFI 绑定（只覆盖 M2 需要的子集）。

#![allow(non_camel_case_types, non_snake_case, dead_code)]

use std::os::raw::{c_char, c_int, c_short, c_void};

pub const VIDEO_FORMAT_H264: c_int = 0x0000_0001;
pub const AUDIO_CONFIGURATION_STEREO: c_int = (0x3 << 16) | (2 << 8) | 0xCA;

pub const KEY_ACTION_DOWN: c_char = 0x03;
pub const KEY_ACTION_UP: c_char = 0x04;
pub const MODIFIER_SHIFT: c_char = 0x01;
pub const MODIFIER_CTRL: c_char = 0x02;
pub const MODIFIER_ALT: c_char = 0x04;
pub const MODIFIER_META: c_char = 0x08;
pub const MODIFIER_EXTENDED: c_char = 0x10;

pub const BUTTON_ACTION_PRESS: c_char = 0x07;
pub const BUTTON_ACTION_RELEASE: c_char = 0x08;
pub const BUTTON_LEFT: c_int = 0x01;
pub const BUTTON_MIDDLE: c_int = 0x02;
pub const BUTTON_RIGHT: c_int = 0x03;

pub const DR_OK: c_int = 0;
pub const DR_NEED_IDR: c_int = -1;

#[repr(C)]
pub struct LENTRY {
    pub next: *mut LENTRY,
    pub data: *mut c_char,
    pub length: c_int,
    pub bufferType: c_int,
}

#[repr(C)]
pub struct DECODE_UNIT {
    pub frameNumber: c_int,
    pub frameType: c_int,
    pub frameHostProcessingLatency: u16,
    pub receiveTimeUs: u64,
    pub enqueueTimeUs: u64,
    pub presentationTimeUs: u64,
    pub rtpTimestamp: u32,
    pub fullLength: c_int,
    pub bufferList: *mut LENTRY,
    pub hdrActive: bool,
    pub colorspace: u8,
}

pub type DecoderRendererSetup =
    Option<unsafe extern "C" fn(c_int, c_int, c_int, c_int, *mut c_void, c_int) -> c_int>;
pub type DecoderRendererStart = Option<unsafe extern "C" fn()>;
pub type DecoderRendererStop = Option<unsafe extern "C" fn()>;
pub type DecoderRendererCleanup = Option<unsafe extern "C" fn()>;
pub type DecoderRendererSubmitDecodeUnit = Option<unsafe extern "C" fn(*mut DECODE_UNIT) -> c_int>;

#[repr(C)]
pub struct DECODER_RENDERER_CALLBACKS {
    pub setup: DecoderRendererSetup,
    pub start: DecoderRendererStart,
    pub stop: DecoderRendererStop,
    pub cleanup: DecoderRendererCleanup,
    pub submitDecodeUnit: DecoderRendererSubmitDecodeUnit,
    pub capabilities: c_int,
}

pub type ConnListenerStageStarting = Option<unsafe extern "C" fn(c_int)>;
pub type ConnListenerStageComplete = Option<unsafe extern "C" fn(c_int)>;
pub type ConnListenerStageFailed = Option<unsafe extern "C" fn(c_int, c_int)>;
pub type ConnListenerConnectionStarted = Option<unsafe extern "C" fn()>;
pub type ConnListenerConnectionTerminated = Option<unsafe extern "C" fn(c_int)>;
pub type ConnListenerLogMessage = Option<unsafe extern "C" fn(*const c_char, ...)>;
pub type ConnListenerRumble = Option<unsafe extern "C" fn(u16, u16, u16)>;
pub type ConnListenerConnectionStatusUpdate = Option<unsafe extern "C" fn(c_int)>;
pub type ConnListenerSetHdrMode = Option<unsafe extern "C" fn(bool)>;
pub type ConnListenerRumbleTriggers = Option<unsafe extern "C" fn(u16, u16, u16)>;
pub type ConnListenerSetMotionEventState = Option<unsafe extern "C" fn(u16, u8, u16)>;
pub type ConnListenerSetControllerLED = Option<unsafe extern "C" fn(u16, u8, u8, u8)>;
pub type ConnListenerSetAdaptiveTriggers =
    Option<unsafe extern "C" fn(u16, u8, u8, u8, *mut u8, *mut u8)>;

pub const AUDIO_CONFIGURATION_MAX_CHANNEL_COUNT: usize = 8;

#[repr(C)]
pub struct OPUS_MULTISTREAM_CONFIGURATION {
    pub sampleRate: c_int,
    pub channelCount: c_int,
    pub streams: c_int,
    pub coupledStreams: c_int,
    pub samplesPerFrame: c_int,
    pub mapping: [u8; AUDIO_CONFIGURATION_MAX_CHANNEL_COUNT],
}

pub type AudioRendererInit = Option<
    unsafe extern "C" fn(
        audio_configuration: c_int,
        opus_config: *const OPUS_MULTISTREAM_CONFIGURATION,
        context: *mut c_void,
        ar_flags: c_int,
    ) -> c_int,
>;
pub type AudioRendererStart = Option<unsafe extern "C" fn()>;
pub type AudioRendererStop = Option<unsafe extern "C" fn()>;
pub type AudioRendererCleanup = Option<unsafe extern "C" fn()>;
pub type AudioRendererDecodeAndPlaySample =
    Option<unsafe extern "C" fn(sample_data: *mut c_char, sample_length: c_int)>;

#[repr(C)]
pub struct AUDIO_RENDERER_CALLBACKS {
    pub init: AudioRendererInit,
    pub start: AudioRendererStart,
    pub stop: AudioRendererStop,
    pub cleanup: AudioRendererCleanup,
    pub decodeAndPlaySample: AudioRendererDecodeAndPlaySample,
    pub capabilities: c_int,
}

#[repr(C)]
pub struct CONNECTION_LISTENER_CALLBACKS {
    pub stageStarting: ConnListenerStageStarting,
    pub stageComplete: ConnListenerStageComplete,
    pub stageFailed: ConnListenerStageFailed,
    pub connectionStarted: ConnListenerConnectionStarted,
    pub connectionTerminated: ConnListenerConnectionTerminated,
    pub logMessage: ConnListenerLogMessage,
    pub rumble: ConnListenerRumble,
    pub connectionStatusUpdate: ConnListenerConnectionStatusUpdate,
    pub setHdrMode: ConnListenerSetHdrMode,
    pub rumbleTriggers: ConnListenerRumbleTriggers,
    pub setMotionEventState: ConnListenerSetMotionEventState,
    pub setControllerLED: ConnListenerSetControllerLED,
    pub setAdaptiveTriggers: ConnListenerSetAdaptiveTriggers,
}

#[repr(C)]
pub struct SERVER_INFORMATION {
    pub address: *const c_char,
    pub serverInfoAppVersion: *const c_char,
    pub serverInfoGfeVersion: *const c_char,
    pub rtspSessionUrl: *const c_char,
    pub serverCodecModeSupport: c_int,
}

#[repr(C)]
pub struct STREAM_CONFIGURATION {
    pub width: c_int,
    pub height: c_int,
    pub fps: c_int,
    pub bitrate: c_int,
    pub packetSize: c_int,
    pub streamingRemotely: c_int,
    pub audioConfiguration: c_int,
    pub supportedVideoFormats: c_int,
    pub clientRefreshRateX100: c_int,
    pub colorSpace: c_int,
    pub colorRange: c_int,
    pub encryptionFlags: c_int,
    pub remoteInputAesKey: [c_char; 16],
    pub remoteInputAesIv: [c_char; 16],
}

extern "C" {
    pub fn LiInitializeServerInformation(info: *mut SERVER_INFORMATION);
    pub fn LiInitializeStreamConfiguration(config: *mut STREAM_CONFIGURATION);
    pub fn LiInitializeVideoCallbacks(callbacks: *mut DECODER_RENDERER_CALLBACKS);
    pub fn LiInitializeConnectionCallbacks(callbacks: *mut CONNECTION_LISTENER_CALLBACKS);
    pub fn LiInitializeAudioCallbacks(callbacks: *mut AUDIO_RENDERER_CALLBACKS);

    pub fn LiStartConnection(
        server_info: *mut SERVER_INFORMATION,
        stream_config: *mut STREAM_CONFIGURATION,
        connection_callbacks: *mut CONNECTION_LISTENER_CALLBACKS,
        decoder_callbacks: *mut DECODER_RENDERER_CALLBACKS,
        audio_callbacks: *mut c_void,
        render_context: *mut c_void,
        dr_flags: c_int,
        audio_context: *mut c_void,
        ar_flags: c_int,
    ) -> c_int;
    pub fn LiStopConnection();
    pub fn LiInterruptConnection();

    pub fn LiSendMouseMoveEvent(delta_x: c_short, delta_y: c_short) -> c_int;
    pub fn LiSendMousePositionEvent(
        x: c_short,
        y: c_short,
        reference_width: c_short,
        reference_height: c_short,
    ) -> c_int;
    pub fn LiSendMouseButtonEvent(action: c_char, button: c_int) -> c_int;
    pub fn LiSendKeyboardEvent(key_code: c_short, key_action: c_char, modifiers: c_char) -> c_int;
    pub fn LiSendScrollEvent(scroll_clicks: c_char) -> c_int;
    pub fn LiSendHighResScrollEvent(scroll_amount: c_short) -> c_int;
}
