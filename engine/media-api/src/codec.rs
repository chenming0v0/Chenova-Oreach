// SPDX-License-Identifier: AGPL-3.0-only
use crate::*;

impl CodecCapability {
    /// Validate evidence advertised by a backend, not a substitute for probing it.
    ///
    /// For HEVC and AV1, each existing max_* tuple represents one successfully
    /// probed 8-bit SDR hardware mode. Keeping the wire shape unchanged preserves
    /// old H264-only peers, which reject unknown fields.
    pub fn validate(&self) -> MediaResult<()> {
        // Do not tighten validation of legacy H264 advertisements. Their
        // existing limits and bit-depth list are checked only when matching.
        if self.codec == VideoCodec::H264 {
            return Ok(());
        }
        if self.max_width == 0
            || self.max_width > 32767
            || self.max_height == 0
            || self.max_height > 32767
            || self.max_fps == 0
            || self.max_fps > 240
            || self.bit_depths != [8]
            || self.hdr
            || self.implementation.is_empty()
            || self.implementation.chars().count() > 512
            || self.implementation.contains('\0')
            || !self.hardware
        {
            return Err(MediaError {
                code: MediaErrorCode::InvalidInput,
                stage: MediaStage::Negotiation,
                detail: "codec 能力必须包含有效的已探测 SDR 8-bit 模式".into(),
                retryable: false,
                upstream_code: None,
            });
        }
        Ok(())
    }

    /// Match a requested SDR mode against this capability's probe evidence.
    ///
    /// Legacy H264 advertisements retain their envelope semantics. Advanced
    /// codecs must match all three dimensions exactly: a successful 1080p60
    /// probe is not evidence for 720p30 or even 1080p30. Multiple records with
    /// the same codec/implementation are therefore meaningful and must remain.
    pub fn supports_options(&self, options: &StreamOptions) -> bool {
        options.validate().is_ok()
            && options.bit_depth == 8
            && !options.hdr
            && self.codec == options.codec
            && self.supports_sdr_mode(options.width, options.height, options.fps)
    }

    pub fn supports_sdr_mode(&self, width: u32, height: u32, fps: u32) -> bool {
        if self.validate().is_err()
            || !(1..=32767).contains(&width)
            || !(1..=32767).contains(&height)
            || !(1..=240).contains(&fps)
            || !self.bit_depths.contains(&8)
        {
            return false;
        }
        if self.codec == VideoCodec::H264 {
            width <= self.max_width && height <= self.max_height && fps <= self.max_fps
        } else {
            width == self.max_width && height == self.max_height && fps == self.max_fps
        }
    }
}

/// Choose a codec before emitting the final stream configuration. The requested
/// resolution and frame rate are never reduced to obtain a more advanced codec.
/// Empty or unprobed capability sets cannot synthesize a fallback capability.
pub fn select_sdr_codec(
    host: &[CodecCapability],
    client: &[CodecCapability],
    width: u32,
    height: u32,
    fps: u32,
) -> Option<VideoCodec> {
    [VideoCodec::Av1, VideoCodec::Hevc, VideoCodec::H264]
        .into_iter()
        .find(|codec| {
            [host, client].into_iter().all(|capabilities| {
                capabilities
                    .iter()
                    .any(|cap| cap.codec == *codec && cap.supports_sdr_mode(width, height, fps))
            })
        })
}
