// SPDX-License-Identifier: AGPL-3.0-or-later

//! H.264 解码与 RGBA 帧转换。
//!
//! 输入为 Moonlight 回调提供的 Annex-B 帧数据，输出可直接交给 Compose 绘制的 RGBA 缓冲。
//! 解码器本身使用 OpenH264（BSD-2-Clause），YUV→RGBA 也由其 SIMD 实现完成。

use openh264::decoder::Decoder;
use openh264::formats::YUVSource;
use openh264::nal_units;

/// 解码错误。
#[derive(Debug, thiserror::Error)]
pub enum VideoError {
    #[error("解码器初始化失败: {0}")]
    Init(String),
    #[error("解码失败: {0}")]
    Decode(String),
}

/// 解码后的 RGBA 帧。
#[derive(Debug, Clone)]
pub struct DecodedFrame {
    pub width: usize,
    pub height: usize,
    /// RGBA8，长度 = width * height * 4。
    pub rgba: Vec<u8>,
}

/// H.264 解码器（单线程使用）。
pub struct H264Decoder {
    decoder: Decoder,
}

impl H264Decoder {
    pub fn new() -> Result<Self, VideoError> {
        let decoder = Decoder::new().map_err(|error| VideoError::Init(error.to_string()))?;
        Ok(Self { decoder })
    }

    /// 解码一帧 Annex-B 数据；无完整画面时返回 `None`。
    ///
    /// 一帧内可能包含多个 NAL（SPS/PPS/IDR 等），逐个送入解码器，返回最后一个完整画面。
    pub fn decode(&mut self, annex_b: &[u8]) -> Result<Option<DecodedFrame>, VideoError> {
        let mut latest = None;
        let mut last_error = None;

        for nal in nal_units(annex_b) {
            match self.decoder.decode(nal) {
                Ok(Some(yuv)) => {
                    let (width, height) = yuv.dimensions();
                    let mut rgba = vec![0u8; yuv.rgba8_len()];
                    yuv.write_rgba8(&mut rgba);
                    latest = Some(DecodedFrame {
                        width,
                        height,
                        rgba,
                    });
                }
                Ok(None) => {}
                Err(error) => last_error = Some(error.to_string()),
            }
        }

        if latest.is_none() {
            if let Some(message) = last_error {
                return Err(VideoError::Decode(message));
            }
        }
        Ok(latest)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use openh264::encoder::Encoder;
    use openh264::formats::YUVBuffer;

    #[test]
    fn decoder_initializes() {
        assert!(H264Decoder::new().is_ok());
    }

    #[test]
    fn decodes_encoded_black_frame() {
        let width = 64;
        let height = 64;
        let yuv = YUVBuffer::new(width, height);
        let mut encoder = Encoder::new().expect("编码器初始化失败");
        let bitstream = encoder.encode(&yuv).expect("编码失败").to_vec();

        let mut decoder = H264Decoder::new().expect("解码器初始化失败");
        let frame = decoder
            .decode(&bitstream)
            .expect("解码失败")
            .expect("应有完整帧");

        assert_eq!(frame.width, width);
        assert_eq!(frame.height, height);
        assert_eq!(frame.rgba.len(), width * height * 4);
        // 全零 YUV 不一定是纯黑（U/V 为零会偏绿），只校验 alpha 与尺寸正确。
        assert_eq!(frame.rgba[3], 255);
    }

    #[test]
    fn invalid_bitstream_does_not_panic() {
        let mut decoder = H264Decoder::new().expect("解码器初始化失败");
        let result = decoder.decode(&[0x00, 0x00, 0x00, 0x01, 0x09, 0xFF]);
        assert!(result.is_err() || result.unwrap().is_none());
    }
}
