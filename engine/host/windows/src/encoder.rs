// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::VideoCodec;

/// 固定上游 probe 最终选中的实际编码器；候选创建日志不能构造此证据。
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct SelectedEncoder {
    codec: VideoCodec,
    implementation: String,
    hardware: Option<bool>,
    /// 每个元素都是真实成功编码的精确 (width, height, fps) 模式。
    pub modes: Vec<(u32, u32, u32)>,
}
impl SelectedEncoder {
    pub fn from_probe(name: &str) -> Option<Self> {
        Self::for_codec(VideoCodec::H264, name)
    }
    pub fn for_codec(codec: VideoCodec, name: &str) -> Option<Self> {
        let (encoder, backend) = name.strip_suffix(']')?.split_once(" [")?;
        if name.len() > 96
            || [encoder, backend].iter().any(|part| {
                part.is_empty()
                    || !part
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_-.".contains(&b))
            })
        {
            return None;
        }
        // 只有锁定上游已知且 codec/backend 两者吻合的编码器才宣称硬编。
        let hardware = match (codec, name) {
            (VideoCodec::H264, "h264_nvenc [nvenc]")
            | (VideoCodec::H264, "h264_qsv [quicksync]")
            | (VideoCodec::H264, "h264_amf [amdvce]")
            | (VideoCodec::H264, "h264_mf [mediafoundation]")
            | (VideoCodec::Hevc, "hevc_nvenc [nvenc]")
            | (VideoCodec::Hevc, "hevc_qsv [quicksync]")
            | (VideoCodec::Hevc, "hevc_amf [amdvce]")
            | (VideoCodec::Hevc, "hevc_mf [mediafoundation]")
            | (VideoCodec::Av1, "av1_nvenc [nvenc]")
            | (VideoCodec::Av1, "av1_qsv [quicksync]")
            | (VideoCodec::Av1, "av1_amf [amdvce]")
            | (VideoCodec::Av1, "av1_mf [mediafoundation]") => Some(true),
            (VideoCodec::H264, "libx264 [software]")
            | (VideoCodec::Hevc, "libx265 [software]")
            | (VideoCodec::Av1, "libaom-av1 [software]") => Some(false),
            _ => None,
        };
        Some(Self {
            codec,
            implementation: name.into(),
            hardware,
            modes: Vec::new(),
        })
    }
    pub fn codec(&self) -> VideoCodec {
        self.codec
    }
    pub fn max_fps(&self) -> u32 {
        self.modes.iter().map(|mode| mode.2).max().unwrap_or(0)
    }
    pub fn implementation(&self) -> &str {
        &self.implementation
    }
    pub fn hardware(&self) -> Option<bool> {
        self.hardware
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn selected_backend_is_bound_to_codec_and_reports_sdr_8bit_capability() {
        for (codec, name, hardware) in [
            (VideoCodec::H264, "h264_nvenc [nvenc]", Some(true)),
            (VideoCodec::H264, "h264_qsv [quicksync]", Some(true)),
            (VideoCodec::H264, "h264_amf [amdvce]", Some(true)),
            (VideoCodec::H264, "h264_mf [mediafoundation]", Some(true)),
            (VideoCodec::H264, "libx264 [software]", Some(false)),
            (VideoCodec::Hevc, "hevc_nvenc [nvenc]", Some(true)),
            (VideoCodec::Av1, "av1_qsv [quicksync]", Some(true)),
        ] {
            let mut selected = SelectedEncoder::for_codec(codec, name).unwrap();
            selected.modes.push((1920, 1080, 60));
            let capability = &crate::codecs(&selected)[0];
            assert_eq!(selected.codec(), codec);
            assert_eq!(selected.hardware(), hardware);
            assert_eq!(capability.implementation, name);
            assert_eq!(capability.hardware, hardware.unwrap_or(false));
            assert_eq!(capability.codec, codec);
            assert_eq!(capability.max_width, 1920);
            assert_eq!(capability.max_height, 1080);
            assert_eq!(capability.max_fps, 60);
            assert_eq!(capability.bit_depths, vec![8]);
            assert!(!capability.hdr);
        }
        for (codec, name) in [
            (VideoCodec::Hevc, "libx265 [software]"),
            (VideoCodec::Av1, "av1_future [future]"),
        ] {
            let selected = SelectedEncoder::for_codec(codec, name).unwrap();
            assert!(crate::codecs(&selected).is_empty());
        }
        assert!(crate::codecs(
            &SelectedEncoder::for_codec(VideoCodec::Hevc, "hevc_nvenc [nvenc]").unwrap()
        )
        .iter()
        .all(|c| c.hardware));
    }

    #[test]
    fn incomplete_or_mismatched_encoder_text_is_not_evidence() {
        for name in [
            "",
            "h264_nvenc",
            "h264_nvenc [nvenc",
            " [nvenc]",
            "pin=1234",
        ] {
            assert!(SelectedEncoder::from_probe(name).is_none());
        }
        assert_eq!(
            SelectedEncoder::for_codec(VideoCodec::Hevc, "h264_nvenc [nvenc]")
                .unwrap()
                .hardware(),
            None
        );
    }
}
