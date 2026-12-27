// SPDX-License-Identifier: AGPL-3.0-only

/// 固定上游 probe 最终选中的 H.264 后端；候选创建日志不能构造此证据。
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct SelectedEncoder {
    implementation: String,
    hardware: Option<bool>,
    pub modes: Vec<(u32, u32, u32)>,
}
impl SelectedEncoder {
    pub fn from_probe(name: &str) -> Option<Self> {
        let (codec, backend) = name.strip_suffix(']')?.split_once(" [")?;
        if name.len() > 96
            || [codec, backend].iter().any(|part| {
                part.is_empty()
                    || !part
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_-.".contains(&b))
            })
        {
            return None;
        }
        // Sunshine 738edb6 的 Windows 后端；MediaFoundation 显式使用 hw_encoding=1。
        let hardware = match name {
            "h264_nvenc [nvenc]"
            | "h264_qsv [quicksync]"
            | "h264_amf [amdvce]"
            | "h264_mf [mediafoundation]" => Some(true),
            "libx264 [software]" => Some(false),
            _ => None,
        };
        Some(Self {
            implementation: name.into(),
            hardware,
            modes: Vec::new(),
        })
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
    fn selected_backends_keep_the_negotiated_h264_sdr_limit() {
        for (name, hardware) in [
            ("h264_nvenc [nvenc]", Some(true)),
            ("h264_qsv [quicksync]", Some(true)),
            ("h264_amf [amdvce]", Some(true)),
            ("h264_mf [mediafoundation]", Some(true)),
            ("libx264 [software]", Some(false)),
            ("h264_future [future]", None),
            ("h264_future [nvenc]", None),
            ("h264_nvenc [software]", None),
        ] {
            let mut selected = SelectedEncoder::from_probe(name).unwrap();
            selected.modes.push((1920, 1080, 60));
            let capability = &crate::codecs(&selected)[0];
            assert_eq!(selected.hardware(), hardware);
            assert_eq!(capability.implementation, name);
            assert_eq!(capability.hardware, hardware.unwrap_or(false));
            assert_eq!(capability.codec, oreach_media_api::VideoCodec::H264);
            assert_eq!(capability.max_width, 1920);
            assert_eq!(capability.max_height, 1080);
            assert_eq!(capability.max_fps, 60);
            assert_eq!(capability.bit_depths, vec![8]);
            assert!(!capability.hdr);
        }
    }

    #[test]
    fn incomplete_or_non_encoder_text_is_not_evidence() {
        for name in [
            "",
            "h264_nvenc",
            "h264_nvenc [nvenc",
            " [nvenc]",
            "pin=1234",
        ] {
            assert!(SelectedEncoder::from_probe(name).is_none());
        }
    }
}
