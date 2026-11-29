// SPDX-License-Identifier: GPL-3.0-or-later

//! Moonlight 串流客户端管线（二改自 moonlight-common-c，GPLv3）。
//!
//! 封装 M2 需要的部分：连接生命周期、H.264 解码单元回调、Opus 音频包回调、输入事件。

#![cfg(windows)]

pub mod ffi;

use std::ffi::CString;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::JoinHandle;

use crossbeam_channel::{Sender, TrySendError};
use parking_lot::Mutex;
use thiserror::Error;

use ffi::{DECODER_RENDERER_CALLBACKS, DECODE_UNIT, LENTRY};

/// 连接事件。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SessionEvent {
    StageStarting(i32),
    StageComplete(i32),
    StageFailed(i32, i32),
    Connected,
    ConnectionStatus(i32),
    Terminated(i32),
    StartReturned(i32),
}

/// Opus 多流音频配置（来自 common-c 的 init 回调）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AudioConfig {
    pub sample_rate: i32,
    pub channels: i32,
    pub streams: i32,
    pub coupled_streams: i32,
    pub samples_per_frame: i32,
    pub mapping: [u8; ffi::AUDIO_CONFIGURATION_MAX_CHANNEL_COUNT],
}

/// 一个 Opus 音频包及其配置。
#[derive(Debug, Clone)]
pub struct AudioPacket {
    pub config: AudioConfig,
    pub data: Vec<u8>,
}

/// 主机信息（来自 /serverinfo 与配对环境）。
#[derive(Debug, Clone)]
pub struct ServerInfo {
    pub address: String,
    pub app_version: String,
    pub gfe_version: Option<String>,
    pub rtsp_session_url: Option<String>,
    pub codec_mode_support: i32,
}

/// 串流参数（MVP：H.264 + 立体声音频配置，但音频回调为空）。
#[derive(Debug, Clone)]
pub struct StreamConfig {
    pub width: i32,
    pub height: i32,
    pub fps: i32,
    pub bitrate_kbps: i32,
    pub packet_size: i32,
    pub streaming_remotely: i32,
    pub supported_video_formats: i32,
    pub client_refresh_rate_x100: i32,
    pub encryption_flags: i32,
    pub remote_input_aes_key: [u8; 16],
    pub remote_input_aes_iv: [u8; 16],
}

impl Default for StreamConfig {
    fn default() -> Self {
        Self {
            width: 1280,
            height: 720,
            fps: 60,
            bitrate_kbps: 12_000,
            packet_size: 1024,
            streaming_remotely: -1,
            supported_video_formats: ffi::VIDEO_FORMAT_H264,
            client_refresh_rate_x100: 6000,
            encryption_flags: 0,
            remote_input_aes_key: [0; 16],
            remote_input_aes_iv: [0; 16],
        }
    }
}

#[derive(Debug, Error)]
pub enum MoonlightError {
    #[error("已有会话在运行")]
    AlreadyRunning,
    #[error("会话未启动")]
    NotRunning,
    #[error("连接线程启动失败: {0}")]
    ThreadStartFailed(String),
    #[error("字符串包含 NUL: {0}")]
    InvalidCString(String),
}

static VIDEO_SINK: Mutex<Option<Sender<Vec<u8>>>> = Mutex::new(None);
static EVENT_SINK: Mutex<Option<Sender<SessionEvent>>> = Mutex::new(None);
static AUDIO_SINK: Mutex<Option<Sender<AudioPacket>>> = Mutex::new(None);
static AUDIO_CONFIG: Mutex<Option<AudioConfig>> = Mutex::new(None);
static SESSION_ACTIVE: AtomicBool = AtomicBool::new(false);

fn emit_event(event: SessionEvent) {
    if let Some(sender) = EVENT_SINK.lock().as_ref() {
        let _ = sender.try_send(event);
    }
}

unsafe extern "C" fn on_setup(
    _video_format: i32,
    _width: i32,
    _height: i32,
    _redraw_rate: i32,
    _context: *mut std::ffi::c_void,
    _dr_flags: i32,
) -> i32 {
    ffi::DR_OK
}

unsafe extern "C" fn on_start() {}
unsafe extern "C" fn on_stop() {}
unsafe extern "C" fn on_cleanup() {}

/// 把 common-c 的 buffer chain 拼成完整 Annex-B 帧。
unsafe fn collect_decode_unit(unit: *mut DECODE_UNIT) -> Vec<u8> {
    if unit.is_null() {
        return Vec::new();
    }
    let unit = &*unit;
    let mut output = Vec::with_capacity(unit.fullLength.max(0) as usize);
    let mut entry: *mut LENTRY = unit.bufferList;
    while !entry.is_null() {
        let node = &*entry;
        if !node.data.is_null() && node.length > 0 {
            let slice = std::slice::from_raw_parts(node.data as *const u8, node.length as usize);
            output.extend_from_slice(slice);
        }
        entry = node.next;
    }
    output
}

unsafe extern "C" fn on_submit_decode_unit(unit: *mut DECODE_UNIT) -> i32 {
    let frame = collect_decode_unit(unit);
    if frame.is_empty() {
        return ffi::DR_OK;
    }
    if let Some(sender) = VIDEO_SINK.lock().as_ref() {
        match sender.try_send(frame) {
            Ok(()) | Err(TrySendError::Full(_)) | Err(TrySendError::Disconnected(_)) => {}
        }
    }
    ffi::DR_OK
}

unsafe extern "C" fn on_audio_init(
    _audio_configuration: i32,
    opus_config: *const ffi::OPUS_MULTISTREAM_CONFIGURATION,
    _context: *mut std::ffi::c_void,
    _ar_flags: i32,
) -> i32 {
    if opus_config.is_null() {
        return -1;
    }
    let config = &*opus_config;
    let mut mapping = [0u8; ffi::AUDIO_CONFIGURATION_MAX_CHANNEL_COUNT];
    mapping.copy_from_slice(&config.mapping);
    *AUDIO_CONFIG.lock() = Some(AudioConfig {
        sample_rate: config.sampleRate,
        channels: config.channelCount,
        streams: config.streams,
        coupled_streams: config.coupledStreams,
        samples_per_frame: config.samplesPerFrame,
        mapping,
    });
    eprintln!(
        "[audio] init: {}Hz {}ch streams={} coupled={} frame={}",
        config.sampleRate,
        config.channelCount,
        config.streams,
        config.coupledStreams,
        config.samplesPerFrame
    );
    ffi::DR_OK
}

unsafe extern "C" fn on_audio_decode(sample_data: *mut std::os::raw::c_char, sample_length: i32) {
    if sample_data.is_null() || sample_length <= 0 {
        return;
    }
    let Some(config) = AUDIO_CONFIG.lock().clone() else {
        return;
    };
    let data =
        std::slice::from_raw_parts(sample_data as *const u8, sample_length as usize).to_vec();
    if let Some(sender) = AUDIO_SINK.lock().as_ref() {
        static FIRST_PACKET: AtomicBool = AtomicBool::new(true);
        if FIRST_PACKET.swap(false, Ordering::SeqCst) {
            eprintln!("[audio] 收到首个音频包: {} bytes", sample_length);
        }
        let _ = sender.try_send(AudioPacket { config, data });
    }
}

unsafe extern "C" fn on_stage_starting(stage: i32) {
    emit_event(SessionEvent::StageStarting(stage));
}

unsafe extern "C" fn on_stage_complete(stage: i32) {
    emit_event(SessionEvent::StageComplete(stage));
}

unsafe extern "C" fn on_stage_failed(stage: i32, error: i32) {
    emit_event(SessionEvent::StageFailed(stage, error));
}

unsafe extern "C" fn on_connection_started() {
    emit_event(SessionEvent::Connected);
}

unsafe extern "C" fn on_connection_terminated(error: i32) {
    emit_event(SessionEvent::Terminated(error));
}

unsafe extern "C" fn on_connection_status(status: i32) {
    emit_event(SessionEvent::ConnectionStatus(status));
}

/// 一次 Moonlight 串流会话。
pub struct MoonlightSession {
    thread: Option<JoinHandle<()>>,
    stop_requested: Arc<AtomicBool>,
}

impl MoonlightSession {
    /// 启动串流。连接过程在后台线程运行；结果通过事件通道上报。
    pub fn start(
        server: ServerInfo,
        config: StreamConfig,
        video_tx: Sender<Vec<u8>>,
        event_tx: Sender<SessionEvent>,
    ) -> Result<Self, MoonlightError> {
        Self::start_with_audio(server, config, video_tx, event_tx, None)
    }

    /// 启动串流，并可选地把 Opus 音频包送到 `audio_tx`。
    pub fn start_with_audio(
        server: ServerInfo,
        config: StreamConfig,
        video_tx: Sender<Vec<u8>>,
        event_tx: Sender<SessionEvent>,
        audio_tx: Option<Sender<AudioPacket>>,
    ) -> Result<Self, MoonlightError> {
        if SESSION_ACTIVE
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return Err(MoonlightError::AlreadyRunning);
        }

        *VIDEO_SINK.lock() = Some(video_tx);
        *EVENT_SINK.lock() = Some(event_tx);
        *AUDIO_SINK.lock() = audio_tx;
        *AUDIO_CONFIG.lock() = None;

        let stop_requested = Arc::new(AtomicBool::new(false));
        let stop_flag = stop_requested.clone();

        let handle = std::thread::Builder::new()
            .name("moonlight-session".to_string())
            .spawn(move || {
                let result = run_session(server, config);
                emit_event(SessionEvent::StartReturned(result));
                // LiStartConnection 成功返回只代表会话已建立（非阻塞），
                // 解码/事件回调仍由 common-c 内部线程驱动，必须保留 sink。
                if result != 0 {
                    *VIDEO_SINK.lock() = None;
                    *EVENT_SINK.lock() = None;
                    *AUDIO_SINK.lock() = None;
                    *AUDIO_CONFIG.lock() = None;
                    SESSION_ACTIVE.store(false, Ordering::SeqCst);
                }
                drop(stop_flag);
            })
            .map_err(|error| {
                SESSION_ACTIVE.store(false, Ordering::SeqCst);
                *VIDEO_SINK.lock() = None;
                *EVENT_SINK.lock() = None;
                *AUDIO_SINK.lock() = None;
                *AUDIO_CONFIG.lock() = None;
                MoonlightError::ThreadStartFailed(error.to_string())
            })?;

        Ok(Self {
            thread: Some(handle),
            stop_requested,
        })
    }

    /// 停止串流并等待连接线程退出。
    pub fn stop(&mut self) {
        self.stop_requested.store(true, Ordering::SeqCst);
        unsafe { ffi::LiInterruptConnection() };
        unsafe { ffi::LiStopConnection() };
        if let Some(handle) = self.thread.take() {
            let _ = handle.join();
        }
        *VIDEO_SINK.lock() = None;
        *EVENT_SINK.lock() = None;
        *AUDIO_SINK.lock() = None;
        *AUDIO_CONFIG.lock() = None;
        SESSION_ACTIVE.store(false, Ordering::SeqCst);
    }
}

impl Drop for MoonlightSession {
    fn drop(&mut self) {
        if self.thread.is_some() {
            self.stop();
        }
    }
}

fn run_session(server: ServerInfo, config: StreamConfig) -> i32 {
    let c_address = match CString::new(server.address) {
        Ok(value) => value,
        Err(_) => return -1,
    };
    let c_version = match CString::new(server.app_version) {
        Ok(value) => value,
        Err(_) => return -1,
    };
    let c_gfe = server
        .gfe_version
        .and_then(|value| CString::new(value).ok());
    let c_rtsp = server
        .rtsp_session_url
        .and_then(|value| CString::new(value).ok());

    unsafe {
        let mut server_info: ffi::SERVER_INFORMATION = std::mem::zeroed();
        ffi::LiInitializeServerInformation(&mut server_info);
        server_info.address = c_address.as_ptr();
        server_info.serverInfoAppVersion = c_version.as_ptr();
        if let Some(value) = &c_gfe {
            server_info.serverInfoGfeVersion = value.as_ptr();
        }
        if let Some(value) = &c_rtsp {
            server_info.rtspSessionUrl = value.as_ptr();
        }
        server_info.serverCodecModeSupport = server.codec_mode_support;

        let mut stream_config: ffi::STREAM_CONFIGURATION = std::mem::zeroed();
        ffi::LiInitializeStreamConfiguration(&mut stream_config);
        stream_config.width = config.width;
        stream_config.height = config.height;
        stream_config.fps = config.fps;
        stream_config.bitrate = config.bitrate_kbps;
        stream_config.packetSize = config.packet_size;
        stream_config.streamingRemotely = config.streaming_remotely;
        stream_config.audioConfiguration = ffi::AUDIO_CONFIGURATION_STEREO;
        stream_config.supportedVideoFormats = config.supported_video_formats;
        stream_config.clientRefreshRateX100 = config.client_refresh_rate_x100;
        stream_config.encryptionFlags = config.encryption_flags;
        for (target, value) in stream_config
            .remoteInputAesKey
            .iter_mut()
            .zip(config.remote_input_aes_key)
        {
            *target = value as std::os::raw::c_char;
        }
        for (target, value) in stream_config
            .remoteInputAesIv
            .iter_mut()
            .zip(config.remote_input_aes_iv)
        {
            *target = value as std::os::raw::c_char;
        }

        let mut decoder_callbacks: DECODER_RENDERER_CALLBACKS = std::mem::zeroed();
        ffi::LiInitializeVideoCallbacks(&mut decoder_callbacks);
        decoder_callbacks.setup = Some(on_setup);
        decoder_callbacks.start = Some(on_start);
        decoder_callbacks.stop = Some(on_stop);
        decoder_callbacks.cleanup = Some(on_cleanup);
        decoder_callbacks.submitDecodeUnit = Some(on_submit_decode_unit);
        decoder_callbacks.capabilities = 0;

        let mut connection_callbacks: ffi::CONNECTION_LISTENER_CALLBACKS = std::mem::zeroed();
        ffi::LiInitializeConnectionCallbacks(&mut connection_callbacks);
        connection_callbacks.stageStarting = Some(on_stage_starting);
        connection_callbacks.stageComplete = Some(on_stage_complete);
        connection_callbacks.stageFailed = Some(on_stage_failed);
        connection_callbacks.connectionStarted = Some(on_connection_started);
        connection_callbacks.connectionTerminated = Some(on_connection_terminated);
        connection_callbacks.connectionStatusUpdate = Some(on_connection_status);

        let has_audio = AUDIO_SINK.lock().is_some();
        let mut audio_callbacks: ffi::AUDIO_RENDERER_CALLBACKS = std::mem::zeroed();
        if has_audio {
            ffi::LiInitializeAudioCallbacks(&mut audio_callbacks);
            audio_callbacks.init = Some(on_audio_init);
            audio_callbacks.decodeAndPlaySample = Some(on_audio_decode);
            audio_callbacks.capabilities = 0;
        }

        ffi::LiStartConnection(
            &mut server_info,
            &mut stream_config,
            &mut connection_callbacks,
            &mut decoder_callbacks,
            if has_audio {
                &mut audio_callbacks as *mut ffi::AUDIO_RENDERER_CALLBACKS as *mut std::ffi::c_void
            } else {
                std::ptr::null_mut()
            },
            std::ptr::null_mut(),
            0,
            std::ptr::null_mut(),
            0,
        )
    }
}

/// 输入事件封装（需在会话建立后调用）。
pub fn send_mouse_move(delta_x: i16, delta_y: i16) -> i32 {
    unsafe { ffi::LiSendMouseMoveEvent(delta_x, delta_y) }
}

pub fn send_mouse_position(x: i16, y: i16, reference_width: i16, reference_height: i16) -> i32 {
    unsafe { ffi::LiSendMousePositionEvent(x, y, reference_width, reference_height) }
}

pub fn send_mouse_button(press: bool, button: i32) -> i32 {
    let action = if press {
        ffi::BUTTON_ACTION_PRESS
    } else {
        ffi::BUTTON_ACTION_RELEASE
    };
    unsafe { ffi::LiSendMouseButtonEvent(action, button) }
}

pub fn send_key(key_code: i16, press: bool, modifiers: i8) -> i32 {
    let action = if press {
        ffi::KEY_ACTION_DOWN
    } else {
        ffi::KEY_ACTION_UP
    };
    unsafe { ffi::LiSendKeyboardEvent(key_code, action, modifiers) }
}

pub fn send_scroll(delta: i8) -> i32 {
    unsafe { ffi::LiSendScrollEvent(delta) }
}

pub fn send_high_res_scroll(delta: i16) -> i32 {
    unsafe { ffi::LiSendHighResScrollEvent(delta) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_stream_config_is_h264_720p() {
        let config = StreamConfig::default();
        assert_eq!(config.width, 1280);
        assert_eq!(config.height, 720);
        assert_eq!(config.supported_video_formats, ffi::VIDEO_FORMAT_H264);
    }

    #[test]
    fn collect_decode_unit_concatenates_buffers() {
        let mut first = [1u8, 2, 3, 4];
        let mut second = [5u8, 6];
        let mut tail = LENTRY {
            next: std::ptr::null_mut(),
            data: second.as_mut_ptr() as *mut std::os::raw::c_char,
            length: second.len() as i32,
            bufferType: 0,
        };
        let mut head = LENTRY {
            next: &mut tail,
            data: first.as_mut_ptr() as *mut std::os::raw::c_char,
            length: first.len() as i32,
            bufferType: 0,
        };
        let mut unit: DECODE_UNIT = unsafe { std::mem::zeroed() };
        unit.fullLength = 6;
        unit.bufferList = &mut head;
        let frame = unsafe { collect_decode_unit(&mut unit) };
        assert_eq!(frame, vec![1, 2, 3, 4, 5, 6]);
    }

    #[test]
    fn constants_match_upstream() {
        assert_eq!(ffi::VIDEO_FORMAT_H264, 1);
        assert_eq!(ffi::KEY_ACTION_DOWN, 3);
        assert_eq!(ffi::BUTTON_ACTION_PRESS, 7);
    }
}
