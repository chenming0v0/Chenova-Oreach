// SPDX-License-Identifier: AGPL-3.0-only
use crate::{encoder::SelectedEncoder, error::fail};
use oreach_media_api::*;
use std::{collections::VecDeque, fs::File, io::Write};

const PIN_PROMPT: &[u8] = b"Please insert pin: ";

/// 提示按字节匹配；日志只保留明确允许的诊断，禁止转存请求或凭据原文。
#[derive(Default)]
pub(crate) struct Observation {
    pub prompts: u64,
    pub encoder: Option<SelectedEncoder>,
    pub modes: crate::stream_modes::StreamModes,
    pub capture_failed: bool,
    pub runtime_capture_failed: bool,
    pub port_failed: bool,
    pub active: u64,
    pub disconnected: u64,
    pub integration: bool,
    pub integration3: bool,
    pub stream: crate::stream_change::StreamState,
    pub stream_log: Option<File>,
    pub pending_client: Option<String>,
    pub diagnostics: VecDeque<String>,
}
impl Observation {
    pub fn ready_encoder(&self) -> MediaResult<Option<SelectedEncoder>> {
        self.stream.health()?;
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
        if self.modes.failed() {
            return Err(fail(
                MediaErrorCode::CaptureUnavailable,
                MediaStage::HostPrepare,
                "精确模式探测或编码会话证据失败",
            ));
        }
        Ok(self.modes.ready().filter(|_| self.integration))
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
                if stdout {
                    out.modes.invalidate("stdout_line_overflow");
                }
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
        crate::diagnostics::output(message, stdout);
        if stdout && message == "OREACH_HOST_INTEGRATION_V3" {
            out.integration3 = true;
            out.integration = true;
        }
        if stdout && out.integration3 {
            if let Some(body) = message.strip_prefix("OREACH_STREAM_SESSION_V2 ") {
                use crate::stream_change::Effect;
                if let Some(log) = &mut out.stream_log {
                    if writeln!(log, "{message}")
                        .and_then(|_| log.flush())
                        .is_err()
                    {
                        out.stream.retire();
                        out.modes.retire("stream_observation_io");
                        out.runtime_capture_failed = true;
                        return;
                    }
                }
                match out.stream.feed(body) {
                    Effect::None => (),
                    Effect::Clear => out.modes.clear_stream(),
                    Effect::Quiescent => out.modes.expected_disconnect(),
                    Effect::Disconnect => {
                        out.disconnected += 1;
                        out.modes.retire("unexpected_stream_disconnect");
                    }
                    Effect::Failed => {
                        out.runtime_capture_failed = true;
                        out.modes.retire("stream_identity_failed");
                    }
                }
                return;
            }
        }
        if stdout && message == "OREACH_HOST_INTEGRATION_V2" {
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
        if stdout && out.integration {
            out.modes.feed(message);
        }
        if stdout {
            // 固定 video.cpp 在 chosen_encoder 确定后才输出 Found H.264；
            // Trying/Creating 可能只是失败的候选，不能用于发布能力。
            if let Some(name) = message.strip_prefix("Found H.264 encoder: ") {
                out.encoder = SelectedEncoder::from_probe(name);
                out.modes.selection_changed(out.encoder.as_ref());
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
            out.modes.retire("client_disconnected");
        }
        if line.contains("Unable to find display or encoder during startup.")
            || line.contains("Video failed to find working encoder")
        {
            out.capture_failed = true;
            out.modes.invalidate("capture_failed");
            out.diagnostics.push_back("上游显示或编码器探测失败".into());
        }
        if !out.modes.probing()
            && (out.encoder.is_some() || out.modes.ready().is_some())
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
            out.modes.invalidate("runtime_capture_failed");
            out.diagnostics
                .push_back("上游运行期桌面采集或编码失败".into());
        }
        if line.contains("Couldn't bind") || line.contains("Address already in use") {
            out.port_failed = true;
            out.modes.invalidate("port_failed");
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
    fn legacy_and_candidate_logs_never_provide_exact_modes() {
        let mut parser = Scanner::default();
        let mut out = Observation::default();
        for message in [
            "OREACH_HOST_INTEGRATION_V1",
            "Trying encoder [nvenc]",
            "Creating encoder [h264_nvenc]",
            "Found H.264 encoder: libx264 [software]",
        ] {
            info(&mut parser, &mut out, message);
            assert!(out.ready_encoder().unwrap().is_none());
        }
        info(&mut parser, &mut out, "OREACH_HOST_INTEGRATION_V2");
        assert!(out.ready_encoder().unwrap().is_none());
        info(
            &mut parser,
            &mut out,
            "Found H.264 encoder: h264_future [nvenc]",
        );
        assert_eq!(out.encoder.as_ref().unwrap().hardware(), None);
        assert!(out.diagnostics.iter().any(|v| v.contains("硬件属性未知")));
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
