// SPDX-License-Identifier: AGPL-3.0-only
use crate::{encoder::SelectedEncoder, error::fail};
use oreach_media_api::*;
use std::collections::VecDeque;

const PIN_PROMPT: &[u8] = b"Please insert pin: ";

/// 提示按字节匹配；日志只保留明确允许的诊断，禁止转存请求或凭据原文。
#[derive(Default)]
pub(crate) struct Observation {
    pub prompts: u64,
    pub encoder: Option<SelectedEncoder>,
    pub capture_failed: bool,
    pub runtime_capture_failed: bool,
    pub port_failed: bool,
    pub active: u64,
    pub disconnected: u64,
    pub integration: bool,
    pub pending_client: Option<String>,
    pub diagnostics: VecDeque<String>,
}
impl Observation {
    pub fn ready_encoder(&self) -> MediaResult<Option<SelectedEncoder>> {
        if self.port_failed {
            return Err(fail(
                MediaErrorCode::PortInUse,
                MediaStage::HostPrepare,
                "Sunshine 监听端口已占用",
            ));
        }
        if self.capture_failed || self.runtime_capture_failed {
            return Err(fail(
                MediaErrorCode::CaptureUnavailable,
                MediaStage::HostPrepare,
                "真实显示采集或编码探测失败",
            ));
        }
        Ok(self.encoder.clone().filter(|_| self.integration))
    }
}
#[derive(Default)]
pub(crate) struct Scanner {
    matched: usize,
    line: Vec<u8>,
    overflow: bool,
}
impl Scanner {
    pub fn feed(&mut self, bytes: &[u8], stdout: bool, out: &mut Observation) {
        for &byte in bytes {
            if stdout {
                if byte == PIN_PROMPT[self.matched] {
                    self.matched += 1;
                } else {
                    self.matched = usize::from(byte == PIN_PROMPT[0]);
                }
                if self.matched == PIN_PROMPT.len() {
                    out.prompts += 1;
                    self.matched = 0;
                    self.line.clear();
                }
            }
            if byte == b'\n' {
                if !self.overflow {
                    Self::line(&self.line, stdout, out);
                }
                self.line.clear();
                self.overflow = false;
            } else if self.line.len() < 4096 {
                self.line.push(byte);
            } else {
                self.overflow = true;
            }
        }
    }
    fn line(bytes: &[u8], stdout: bool, out: &mut Observation) {
        let line = String::from_utf8_lossy(bytes);
        let message = line
            .split_once(": Info: ")
            .map(|(_, s)| s)
            .or_else(|| line.split_once("Info: ").map(|(_, s)| s))
            .unwrap_or(&line)
            .trim();
        if stdout && message == "OREACH_HOST_INTEGRATION_V1" {
            out.integration = true;
        }
        if let Some(json) = message.strip_prefix("OREACH_PAIR_PENDING_V1 ") {
            out.pending_client = serde_json::from_str::<serde_json::Value>(json)
                .ok()
                .and_then(|v| {
                    v["client_unique_id"]
                        .as_str()
                        .filter(|s| s.chars().count() <= 128)
                        .map(str::to_owned)
                });
        }
        if stdout {
            // 固定 video.cpp 在 chosen_encoder 确定后才输出 Found H.264；
            // Trying/Creating 可能只是失败的候选，不能用于发布能力。
            if let Some(name) = message.strip_prefix("Found H.264 encoder: ") {
                out.encoder = SelectedEncoder::from_probe(name);
                if let Some(encoder) = &out.encoder {
                    out.diagnostics.push_back(format!("H.264 encoder={name}"));
                    if encoder.hardware().is_none() {
                        out.diagnostics.push_back(
                            "选中编码器不在固定 Windows 后端映射中，硬件属性未知".into(),
                        );
                    }
                }
            }
        }
        if message == "CLIENT CONNECTED" {
            out.active += 1;
        }
        if message == "CLIENT DISCONNECTED" {
            out.disconnected += 1;
        }
        if line.contains("Unable to find display or encoder during startup.")
            || line.contains("Video failed to find working encoder")
        {
            out.capture_failed = true;
            out.diagnostics.push_back("上游显示或编码器探测失败".into());
        }
        if out.encoder.is_some()
            && [
                "Couldn't acquire next frame",
                "Failed to map texture",
                "Could not convert image",
                "Could not encode video packet",
                "No displays were found after reenumeration!",
                "Failed to locate an output device",
            ]
            .iter()
            .any(|value| line.contains(value))
        {
            out.runtime_capture_failed = true;
            out.diagnostics
                .push_back("上游运行期桌面采集或编码失败".into());
        }
        if line.contains("Couldn't bind") || line.contains("Address already in use") {
            out.port_failed = true;
            out.diagnostics.push_back("上游监听端口绑定失败".into());
        }
        while out.diagnostics.len() > 16 {
            out.diagnostics.pop_front();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn info(parser: &mut Scanner, out: &mut Observation, message: &str) {
        parser.feed(format!("[time]: Info: {message}\n").as_bytes(), true, out);
    }

    #[test]
    fn candidates_cannot_publish_hardware_and_software_fallback_is_selected() {
        let mut parser = Scanner::default();
        let mut out = Observation::default();
        for message in [
            "OREACH_HOST_INTEGRATION_V1",
            "Trying encoder [nvenc]",
            "Creating encoder [h264_nvenc]",
            "Encoder [nvenc] failed",
            "Trying encoder [quicksync]",
            "Encoder [quicksync] is not supported on this GPU",
            "Trying encoder [software]",
            "Creating encoder [libx264]",
            "Found HEVC encoder: hevc_nvenc [nvenc]",
        ] {
            info(&mut parser, &mut out, message);
            assert!(out.ready_encoder().unwrap().is_none());
        }
        info(
            &mut parser,
            &mut out,
            "Found H.264 encoder: libx264 [software]",
        );
        let selected = out.ready_encoder().unwrap().unwrap();
        assert_eq!(selected.implementation(), "libx264 [software]");
        assert_eq!(selected.hardware(), Some(false));
    }

    #[test]
    fn hardware_selection_requires_same_process_integration_and_complete_stdout_line() {
        let line = b"[time]: Info: Found H.264 encoder: h264_nvenc [nvenc]\n";
        for split in 0..line.len() {
            let mut parser = Scanner::default();
            let mut out = Observation::default();
            parser.feed(line, false, &mut out);
            assert!(out.encoder.is_none());
            parser.feed(&line[..split], true, &mut out);
            assert!(out.encoder.is_none());
            parser.feed(&line[split..], true, &mut out);
            assert!(out.ready_encoder().unwrap().is_none());
            info(&mut parser, &mut out, "OREACH_HOST_INTEGRATION_V1");
            assert_eq!(out.ready_encoder().unwrap().unwrap().hardware(), Some(true));
        }
    }

    #[test]
    fn unknown_selected_encoder_preserves_identity_without_claiming_hardware() {
        let mut parser = Scanner::default();
        let mut out = Observation::default();
        info(&mut parser, &mut out, "OREACH_HOST_INTEGRATION_V1");
        info(
            &mut parser,
            &mut out,
            "Found H.264 encoder: h264_new [nvenc]",
        );
        let selected = out.ready_encoder().unwrap().unwrap();
        assert_eq!(selected.implementation(), "h264_new [nvenc]");
        assert_eq!(selected.hardware(), None);
        assert!(!crate::codec(&selected).hardware);
        assert!(out.diagnostics.iter().any(|v| v.contains("硬件属性未知")));
    }

    #[test]
    fn final_failures_override_selection_and_restart_needs_new_evidence() {
        for (failure, code) in [
            (
                "Fatal: Unable to find display or encoder during startup.",
                MediaErrorCode::CaptureUnavailable,
            ),
            (
                "Error: Video failed to find working encoder",
                MediaErrorCode::CaptureUnavailable,
            ),
            (
                "Error: Could not encode video packet",
                MediaErrorCode::CaptureUnavailable,
            ),
            (
                "Error: Couldn't bind HTTP server",
                MediaErrorCode::PortInUse,
            ),
        ] {
            let mut parser = Scanner::default();
            let mut out = Observation::default();
            info(&mut parser, &mut out, "OREACH_HOST_INTEGRATION_V1");
            info(
                &mut parser,
                &mut out,
                "Found H.264 encoder: h264_qsv [quicksync]",
            );
            assert!(out.ready_encoder().unwrap().is_some());
            parser.feed(format!("[time]: {failure}\n").as_bytes(), true, &mut out);
            assert_eq!(out.ready_encoder().unwrap_err().code, code);
            // 失败后的候选成功日志不能抹除最终失败；新进程必须重新探测。
            info(
                &mut parser,
                &mut out,
                "Found H.264 encoder: libx264 [software]",
            );
            assert!(out.ready_encoder().is_err());
            let restarted = Observation::default();
            assert!(restarted.ready_encoder().unwrap().is_none());
            assert!(!restarted.integration);
        }
    }

    #[test]
    fn recognizes_every_prompt_split_without_newline() {
        for split in 0..=PIN_PROMPT.len() {
            let mut parser = Scanner::default();
            let mut out = Observation::default();
            parser.feed(&PIN_PROMPT[..split], true, &mut out);
            parser.feed(&PIN_PROMPT[split..], true, &mut out);
            assert_eq!(out.prompts, 1);
        }
    }
    #[test]
    fn stderr_and_secret_lines_never_submit_or_escape() {
        let mut parser = Scanner::default();
        let mut out = Observation::default();
        parser.feed(
            b"Please insert pin: \nrikey=secret pin=1234\n",
            false,
            &mut out,
        );
        assert_eq!(out.prompts, 0);
        assert!(out.diagnostics.is_empty());
        parser.feed(
            b"[time]: Info: Found H.264 encoder: libx264 [software]\n",
            true,
            &mut out,
        );
        assert_eq!(
            out.encoder.as_ref().map(SelectedEncoder::implementation),
            Some("libx264 [software]")
        );
    }
}
