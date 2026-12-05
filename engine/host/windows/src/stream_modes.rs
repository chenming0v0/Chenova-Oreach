// SPDX-License-Identifier: AGPL-3.0-only
use crate::encoder::SelectedEncoder;
use serde_json::{json, Value};
use std::time::{Duration, Instant};

pub(crate) const RATES: [u32; 5] = [30, 60, 90, 120, 144];
const IDENTITY: &[&str] = &["output", "adapter", "encoder", "backend"];
const TUPLE: &[&str] = &["width", "height", "fps", "bit_depth", "hdr"];

#[derive(Clone, Debug)]
struct Tuple {
    accepted: bool,
    stage: String,
    bitrate_bps: u64,
}
#[derive(Clone, Debug)]
pub(crate) struct ModeTable {
    round: u64,
    output: String,
    adapter: String,
    encoder: SelectedEncoder,
    tuples: [Tuple; 5],
}
impl ModeTable {
    pub fn selected(&self) -> SelectedEncoder {
        // v1 只有上限包络：遇到第一个未验证产品档位即停止，不能跨洞取最大值。
        let max_fps = RATES
            .iter()
            .zip(&self.tuples)
            .take_while(|(_, t)| t.accepted)
            .map(|(fps, _)| *fps)
            .last()
            .unwrap_or(0);
        self.encoder.clone().with_max_fps(max_fps)
    }
    fn matches(&self, value: &Value) -> bool {
        value["output"] == self.output
            && value["adapter"] == self.adapter
            && selected(value).as_ref() == Some(&self.encoder)
    }
    fn json(&self) -> Value {
        json!({"round":self.round, "output":self.output, "adapter":self.adapter,
            "implementation":self.encoder.implementation(), "hardware":self.encoder.hardware(),
            "hardware_reason":if self.encoder.hardware().is_none() { Some("固定后端映射未知") } else { None },
            "max_fps":self.selected().max_fps(), "level":"configure_and_idr",
            "tuples":RATES.iter().zip(&self.tuples).map(|(fps,t)| json!({
                "width":1280,"height":720,"fps":fps,"bit_depth":8,"hdr":false,
                "accepted":t.accepted,"stage":t.stage,"bitrate_bps":t.bitrate_bps
            })).collect::<Vec<_>>()})
    }
}
struct Pending {
    round: u64,
    output: String,
    identity: Option<(String, SelectedEncoder)>,
    tuples: [Option<Tuple>; 5],
    started: Instant,
}
#[derive(Default)]
pub(crate) struct StreamModes {
    latest_round: u64,
    retired: bool,
    awaiting_probe: bool,
    pending: Option<Pending>,
    table: Option<ModeTable>,
    failure: Option<&'static str>,
    revision: u64,
    stream_pending: Option<u64>,
    stream: Option<Value>,
}
impl StreamModes {
    pub fn retire(&mut self, reason: &'static str) {
        self.invalidate(reason);
        self.retired = true;
    }
    pub fn invalidate(&mut self, reason: &'static str) {
        self.pending = None;
        self.table = None;
        self.stream_pending = None;
        self.stream = None;
        self.failure = Some(reason);
    }
    pub fn probing(&self) -> bool {
        self.pending.is_some()
    }
    pub fn failed(&self) -> bool {
        self.failure.is_some()
            || self
                .pending
                .as_ref()
                .is_some_and(|p| p.started.elapsed() >= Duration::from_secs(30))
    }
    pub fn ready(&self) -> Option<SelectedEncoder> {
        self.table.as_ref().map(ModeTable::selected)
    }
    pub fn selection_changed(&mut self, encoder: Option<&SelectedEncoder>) {
        if self
            .table
            .as_ref()
            .is_some_and(|t| Some(&t.encoder) != encoder)
        {
            self.invalidate("selected_backend_changed");
        }
    }
    pub fn supports_options(&self, options: &oreach_media_api::StreamOptions) -> bool {
        !self.retired
            && !self.failed()
            && options.width == 1280
            && options.height == 720
            && options.codec == oreach_media_api::VideoCodec::H264
            && options.bit_depth == 8
            && !options.hdr
            && (2000..=500000).contains(&options.bitrate_kbps)
            && self.table.as_ref().is_some_and(|t| {
                RATES
                    .iter()
                    .position(|r| *r == options.fps)
                    .is_some_and(|i| t.tuples[i].accepted)
            })
    }
    pub fn matches_receipt(&self, receipt: &oreach_media_api::HostStreamReceiptV2) -> bool {
        !self.retired
            && !self.failed()
            && self.stream.as_ref().is_some_and(|v| {
                receipt.probe_round == Some(self.latest_round)
                    && v["revision"].as_u64() == Some(receipt.config_revision.get())
                    && v["encoder"] == receipt.encoder
                    && v["backend"] == receipt.backend
                    && v["width"].as_u64() == receipt.actual.width.map(u64::from)
                    && v["height"].as_u64() == receipt.actual.height.map(u64::from)
                    && v["fps_num"].as_u64() == receipt.actual.fps_num.map(u64::from)
                    && v["fps_den"].as_u64() == receipt.actual.fps_den.map(u64::from)
                    && v["bitrate_bps"].as_u64() == receipt.actual.encoder_bitrate_bps
            })
    }
    pub fn expected_disconnect(&mut self) {
        self.clear_stream();
        self.awaiting_probe = true;
    }
    pub fn clear_stream(&mut self) {
        self.stream_pending = None;
        self.stream = None;
    }
    pub fn diagnostics(&self) -> Value {
        json!({"round":self.latest_round,"pending":self.probing(),
            "failure":if self.failed() { Some(self.failure.unwrap_or("probe_timeout")) } else { None },
            "table":self.table.as_ref().map(ModeTable::json),"stream":self.stream})
    }
    pub fn feed(&mut self, message: &str) {
        if self.retired {
            return;
        }
        let parsed = if let Some(body) = message.strip_prefix("OREACH_STREAM_PROBE_V1 ") {
            serde_json::from_str::<Value>(body).ok().map(|v| (false, v))
        } else if let Some(body) = message.strip_prefix("OREACH_STREAM_CONFIG_V1 ") {
            serde_json::from_str::<Value>(body).ok().map(|v| (true, v))
        } else {
            return;
        };
        let Some((stream, value)) = parsed else {
            self.invalidate("malformed_evidence");
            return;
        };
        // 断开到新launch探测之间，迟到的旧配置不能永久污染进程collector；真实失败仍处理。
        if stream && self.awaiting_probe && value["event"] != "failed" {
            return;
        }
        let Some(round) = value["round"].as_u64().filter(|v| *v > 0) else {
            self.invalidate("invalid_round");
            return;
        };
        // stdout 有序；旧轮的迟到事件不能覆盖或恢复本轮证据。
        if round < self.latest_round {
            return;
        }
        let valid = if stream {
            self.stream_event(round, &value)
        } else {
            self.probe_event(round, &value)
        };
        if !valid {
            self.latest_round = self.latest_round.max(round);
            self.invalidate("invalid_or_incomplete_evidence");
        }
    }
    fn probe_event(&mut self, round: u64, v: &Value) -> bool {
        match v["event"].as_str() {
            Some("begin") => {
                if round <= self.latest_round
                    || !keys(v, &["event", "round", "output", "count"], &[])
                    || v["count"] != 5
                    || output(v).is_none()
                {
                    return false;
                }
                self.latest_round = round;
                self.awaiting_probe = false;
                self.table = None;
                self.clear_stream();
                self.failure = None;
                self.pending = Some(Pending {
                    round,
                    output: output(v).unwrap().into(),
                    identity: None,
                    tuples: std::array::from_fn(|_| None),
                    started: Instant::now(),
                });
                true
            }
            Some("tuple") => {
                if !keys(
                    v,
                    &["event", "round", "accepted", "stage", "bitrate_bps"],
                    &[IDENTITY, TUPLE],
                ) {
                    return false;
                }
                let Some(index) = tuple_index(v) else {
                    return false;
                };
                let Some(accepted) = v["accepted"].as_bool() else {
                    return false;
                };
                let Some(bitrate) = v["bitrate_bps"].as_u64() else {
                    return false;
                };
                let Some(stage) = v["stage"].as_str().filter(|s| {
                    matches!(
                        *s,
                        "display"
                            | "identity"
                            | "device"
                            | "configure"
                            | "convert"
                            | "idr"
                            | "deadline"
                            | "configuration"
                    )
                }) else {
                    return false;
                };
                if accepted && (stage != "idr" || bitrate == 0) {
                    return false;
                }
                let Some(encoder) = selected(v) else {
                    return false;
                };
                let Some(adapter) = adapter(v, !accepted) else {
                    return false;
                };
                let Some(p) = &mut self.pending else {
                    return false;
                };
                if round != p.round || v["output"] != p.output || p.tuples[index].is_some() {
                    return false;
                }
                if let Some((previous_adapter, previous_encoder)) = &p.identity {
                    if previous_encoder != &encoder
                        || (!adapter.is_empty() && previous_adapter != adapter)
                    {
                        return false;
                    }
                } else if !adapter.is_empty() {
                    p.identity = Some((adapter.into(), encoder));
                }
                p.tuples[index] = Some(Tuple {
                    accepted,
                    stage: stage.into(),
                    bitrate_bps: bitrate,
                });
                true
            }
            Some("end") => {
                if !keys(
                    v,
                    &["event", "round", "count", "complete", "baseline"],
                    &[IDENTITY],
                ) || v["complete"] != true
                    || v["baseline"] != true
                    || v["count"] != 5
                {
                    return false;
                }
                let Some(p) = self.pending.take() else {
                    return false;
                };
                let Some((adapter, encoder)) = p.identity else {
                    return false;
                };
                if p.started.elapsed() >= Duration::from_secs(30)
                    || round != p.round
                    || v["output"] != p.output
                    || v["adapter"] != adapter
                    || selected(v).as_ref() != Some(&encoder)
                    || p.tuples.iter().any(Option::is_none)
                    || !p.tuples[0].as_ref().is_some_and(|t| t.accepted)
                {
                    return false;
                }
                self.table = Some(ModeTable {
                    round,
                    output: p.output,
                    adapter,
                    encoder,
                    tuples: p.tuples.map(Option::unwrap),
                });
                true
            }
            _ => false,
        }
    }
    fn stream_event(&mut self, round: u64, v: &Value) -> bool {
        if round != self.latest_round {
            return false;
        }
        let Some(revision) = v["revision"].as_u64().filter(|v| *v > 0) else {
            return false;
        };
        if revision < self.revision {
            return true;
        }
        match v["event"].as_str() {
            Some("begin") => {
                if !keys(v, &["event", "round", "revision"], &[])
                    || revision <= self.revision
                    || self.table.is_none()
                {
                    return false;
                }
                self.revision = revision;
                self.stream_pending = Some(revision);
                self.stream = None;
                true
            }
            Some("configured") => {
                if !keys(
                    v,
                    &[
                        "event",
                        "round",
                        "revision",
                        "fps_num",
                        "fps_den",
                        "bitrate_bps",
                        "stage",
                    ],
                    &[IDENTITY, TUPLE],
                ) || self.stream_pending != Some(revision)
                    || v["stage"] != "session_created"
                {
                    return false;
                }
                let Some(table) = &self.table else {
                    return false;
                };
                let Some(index) = tuple_index(v) else {
                    return false;
                };
                let Some(den) = v["fps_den"].as_u64().filter(|v| *v > 0 && *v <= 1001) else {
                    return false;
                };
                if !table.matches(v)
                    || !table.tuples[index].accepted
                    || v["fps_num"].as_u64() != Some(u64::from(RATES[index]) * den)
                    || !v["bitrate_bps"].as_u64().is_some_and(|b| b > 0)
                {
                    return false;
                }
                self.stream_pending = None;
                self.stream = Some(v.clone());
                true
            }
            Some("failed") => false,
            _ => false,
        }
    }
}
fn keys(v: &Value, base: &[&str], groups: &[&[&str]]) -> bool {
    let Some(o) = v.as_object() else {
        return false;
    };
    o.len() == base.len() + groups.iter().map(|g| g.len()).sum::<usize>()
        && base
            .iter()
            .chain(groups.iter().flat_map(|g| g.iter()))
            .all(|k| o.contains_key(*k))
}
fn output(v: &Value) -> Option<&str> {
    v["output"].as_str().filter(|s| {
        s.strip_prefix(r"\\.\DISPLAY").is_some_and(|n| {
            !n.is_empty() && n.len() <= 10 && n.bytes().all(|b| b.is_ascii_digit())
        })
    })
}
fn adapter(v: &Value, empty: bool) -> Option<&str> {
    v["adapter"].as_str().filter(|s| {
        (empty && s.is_empty())
            || (s.len() <= 32
                && s.split_once(':')
                    .is_some_and(|(hi, lo)| hi.parse::<i32>().is_ok() && lo.parse::<u32>().is_ok()))
    })
}
fn selected(v: &Value) -> Option<SelectedEncoder> {
    SelectedEncoder::from_probe(&format!(
        "{} [{}]",
        v["encoder"].as_str()?,
        v["backend"].as_str()?
    ))
}
fn tuple_index(v: &Value) -> Option<usize> {
    if v["width"] != 1280 || v["height"] != 720 || v["bit_depth"] != 8 || v["hdr"] != false {
        return None;
    }
    RATES
        .iter()
        .position(|fps| v["fps"].as_u64() == Some(u64::from(*fps)))
}

#[cfg(test)]
#[path = "../../../../tests/media/windows-host/stream_modes.rs"]
mod tests;
