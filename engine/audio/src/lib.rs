// SPDX-License-Identifier: AGPL-3.0-or-later

//! Opus 多流音频解码与播放。
//!
//! Sunshine/Moonlight 使用 Opus multistream（最多 8 声道）。解码走 libopus
//! （`audiopus_sys`），播放走 cpal（Windows 为 WASAPI）。无输出设备时只解码
//! 并统计，不崩溃，便于 CI/无声卡环境。

use std::collections::VecDeque;
use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use opusic_sys as opus;
use parking_lot::Mutex;
use thiserror::Error;

/// Opus 多流配置（对应 OPUS_MULTISTREAM_CONFIGURATION）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpusStreamConfig {
    pub sample_rate: i32,
    pub channels: i32,
    pub streams: i32,
    pub coupled_streams: i32,
    pub samples_per_frame: i32,
    pub mapping: [u8; 8],
}

impl Default for OpusStreamConfig {
    fn default() -> Self {
        Self {
            sample_rate: 48_000,
            channels: 2,
            streams: 1,
            coupled_streams: 1,
            samples_per_frame: 240,
            mapping: [0, 1, 0, 0, 0, 0, 0, 0],
        }
    }
}

#[derive(Debug, Error)]
pub enum AudioError {
    #[error("Opus 解码器创建失败: {0}")]
    DecoderInit(i32),
    #[error("Opus 解码失败: {0}")]
    Decode(i32),
    #[error("音频输出设备不可用: {0}")]
    OutputUnavailable(String),
    #[error("音频输出流创建失败: {0}")]
    Stream(String),
}

struct MultistreamDecoder {
    raw: *mut opus::OpusMSDecoder,
    config: OpusStreamConfig,
}

// libopus 解码器只在单一音频线程内使用；指针本身不共享。
unsafe impl Send for MultistreamDecoder {}

impl MultistreamDecoder {
    fn new(config: OpusStreamConfig) -> Result<Self, AudioError> {
        let mut error = 0;
        let raw = unsafe {
            opus::opus_multistream_decoder_create(
                config.sample_rate,
                config.channels,
                config.streams,
                config.coupled_streams,
                config.mapping.as_ptr(),
                &mut error,
            )
        };
        if raw.is_null() || error != opus::OPUS_OK {
            return Err(AudioError::DecoderInit(error));
        }
        Ok(Self { raw, config })
    }

    fn decode(&mut self, packet: &[u8]) -> Result<Vec<i16>, AudioError> {
        let samples = (self.config.samples_per_frame.max(0) as usize)
            .saturating_mul(self.config.channels.max(1) as usize);
        let mut pcm = vec![0i16; samples];
        let decoded = unsafe {
            opus::opus_multistream_decode(
                self.raw,
                packet.as_ptr(),
                packet.len() as i32,
                pcm.as_mut_ptr(),
                self.config.samples_per_frame,
                0,
            )
        };
        if decoded < 0 {
            return Err(AudioError::Decode(decoded));
        }
        pcm.truncate(
            (decoded.max(0) as usize).saturating_mul(self.config.channels.max(1) as usize),
        );
        Ok(pcm)
    }
}

impl Drop for MultistreamDecoder {
    fn drop(&mut self) {
        if !self.raw.is_null() {
            unsafe { opus::opus_multistream_decoder_destroy(self.raw) };
            self.raw = std::ptr::null_mut();
        }
    }
}

/// 播放统计。
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct AudioStats {
    pub packets: u64,
    pub decoded_frames: u64,
    pub dropped_packets: u64,
    pub output_active: bool,
}

struct SharedBuffer {
    samples: VecDeque<f32>,
    stats: AudioStats,
}

/// 音频播放器：解码 + 可选输出。
pub struct AudioPlayer {
    decoder: Option<MultistreamDecoder>,
    buffer: Arc<Mutex<SharedBuffer>>,
    stream: Option<cpal::Stream>,
    config: OpusStreamConfig,
    max_buffer_samples: usize,
}

impl AudioPlayer {
    pub fn new(config: OpusStreamConfig) -> Self {
        let max_buffer_samples =
            (config.sample_rate.max(1) as usize).saturating_mul(config.channels.max(1) as usize);
        let buffer = Arc::new(Mutex::new(SharedBuffer {
            samples: VecDeque::new(),
            stats: AudioStats::default(),
        }));

        let decoder = match MultistreamDecoder::new(config.clone()) {
            Ok(decoder) => Some(decoder),
            Err(error) => {
                eprintln!("[audio] 解码器初始化失败，音频将禁用: {error}");
                None
            }
        };

        let stream = match Self::build_output(config.clone(), Arc::clone(&buffer)) {
            Ok(stream) => {
                buffer.lock().stats.output_active = true;
                Some(stream)
            }
            Err(error) => {
                eprintln!("[audio] 输出设备不可用，仅解码统计: {error}");
                None
            }
        };

        Self {
            decoder,
            buffer,
            stream,
            config,
            max_buffer_samples,
        }
    }

    fn build_output(
        config: OpusStreamConfig,
        buffer: Arc<Mutex<SharedBuffer>>,
    ) -> Result<cpal::Stream, AudioError> {
        let host = cpal::default_host();
        let device = host
            .default_output_device()
            .ok_or_else(|| AudioError::OutputUnavailable("没有默认输出设备".to_string()))?;
        let stream_config = cpal::StreamConfig {
            channels: config.channels.max(1) as u16,
            sample_rate: cpal::SampleRate(config.sample_rate.max(1) as u32),
            buffer_size: cpal::BufferSize::Default,
        };
        let stream = device
            .build_output_stream(
                &stream_config,
                move |data: &mut [f32], _| {
                    let mut shared = buffer.lock();
                    for sample in data.iter_mut() {
                        *sample = shared.samples.pop_front().unwrap_or(0.0);
                    }
                },
                |error| eprintln!("[audio] 输出流错误: {error}"),
                None,
            )
            .map_err(|error| AudioError::Stream(error.to_string()))?;
        stream
            .play()
            .map_err(|error| AudioError::Stream(error.to_string()))?;
        Ok(stream)
    }

    /// 解码一个 Opus 包并送入播放缓冲。
    pub fn push_packet(&mut self, packet: &[u8]) -> Result<(), AudioError> {
        let Some(decoder) = self.decoder.as_mut() else {
            self.buffer.lock().stats.dropped_packets += 1;
            return Ok(());
        };
        let pcm = decoder.decode(packet)?;
        let mut shared = self.buffer.lock();
        shared.stats.packets += 1;
        shared.stats.decoded_frames += 1;
        if self.stream.is_some() {
            for sample in pcm {
                shared.samples.push_back(sample as f32 / 32768.0);
            }
            while shared.samples.len() > self.max_buffer_samples.saturating_mul(4) {
                shared.samples.pop_front();
            }
        }
        Ok(())
    }

    pub fn stats(&self) -> AudioStats {
        self.buffer.lock().stats
    }

    pub fn config(&self) -> &OpusStreamConfig {
        &self.config
    }

    pub fn stop(&mut self) {
        if let Some(stream) = self.stream.take() {
            drop(stream);
        }
        self.buffer.lock().stats.output_active = false;
    }
}

impl Drop for AudioPlayer {
    fn drop(&mut self) {
        self.stop();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn encode_silence(config: &OpusStreamConfig, frames: usize) -> Vec<Vec<u8>> {
        let mut error = 0;
        let encoder = unsafe {
            opus::opus_multistream_encoder_create(
                config.sample_rate,
                config.channels,
                config.streams,
                config.coupled_streams,
                config.mapping.as_ptr(),
                opus::OPUS_APPLICATION_AUDIO,
                &mut error,
            )
        };
        assert!(!encoder.is_null());
        assert_eq!(error, opus::OPUS_OK);

        let samples_per_frame = config.samples_per_frame as usize;
        let pcm = vec![0i16; samples_per_frame * config.channels as usize];
        let mut packets = Vec::new();
        for _ in 0..frames {
            let mut output = vec![0u8; 4000];
            let length = unsafe {
                opus::opus_multistream_encode(
                    encoder,
                    pcm.as_ptr(),
                    config.samples_per_frame,
                    output.as_mut_ptr(),
                    output.len() as i32,
                )
            };
            assert!(length > 0);
            output.truncate(length as usize);
            packets.push(output);
        }
        unsafe { opus::opus_multistream_encoder_destroy(encoder) };
        packets
    }

    #[test]
    fn decode_multistream_roundtrip() {
        let config = OpusStreamConfig::default();
        let packets = encode_silence(&config, 3);
        let mut decoder = MultistreamDecoder::new(config.clone()).unwrap();
        for packet in packets {
            let pcm = decoder.decode(&packet).unwrap();
            assert_eq!(
                pcm.len(),
                config.samples_per_frame as usize * config.channels as usize
            );
        }
    }

    #[test]
    fn player_decodes_without_output_device() {
        let config = OpusStreamConfig::default();
        let packets = encode_silence(&config, 2);
        let mut player = AudioPlayer::new(config);
        for packet in &packets {
            player.push_packet(packet).unwrap();
        }
        let stats = player.stats();
        assert_eq!(stats.packets, 2);
        assert_eq!(stats.decoded_frames, 2);
    }
}
