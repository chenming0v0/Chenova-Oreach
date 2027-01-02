// SPDX-License-Identifier: AGPL-3.0-only
use crate::encoder::SelectedEncoder;
use oreach_media_api::{StreamOptions, VideoCodec};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::time::{Duration, Instant};

pub(crate) const RATES: [u32; 5] = [30, 60, 90, 120, 144];
const IDENTITY: &[&str] = &["output", "adapter", "encoder", "backend", "codec"];
const END_IDENTITY: &[&str] = &["output", "adapter", "encoder", "backend"];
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
    encoders: Vec<SelectedEncoder>,
    tuples: BTreeMap<(String, u32, u32, u32), Tuple>,
}
impl ModeTable {
    pub fn selected(&self) -> SelectedEncoder {
        self.selected_all()
            .into_iter()
            .find(|e| e.codec() == VideoCodec::H264)
            .expect("complete H264 baseline")
    }
    pub fn selected_all(&self) -> Vec<SelectedEncoder> {
        self.encoders
            .iter()
            .cloned()
            .map(|mut encoder| {
                let codec = codec_key(encoder.codec());
                if encoder.codec() == VideoCodec::H264 {
                    let sizes: BTreeSet<_> = self
                        .tuples
                        .keys()
                        .filter(|(c, _, _, _)| c.as_str() == codec)
                        .map(|(_, w, h, _)| (*w, *h))
                        .collect();
                    for (w, h) in sizes {
                        if let Some(fps) = RATES
                            .into_iter()
                            .take_while(|fps| {
                                self.tuples
                                    .get(&(codec.into(), w, h, *fps))
                                    .is_some_and(|t| t.accepted)
                            })
                            .last()
                        {
                            encoder.modes.push((w, h, fps));
                        }
                    }
                } else {
                    for ((c, w, h, fps), tuple) in &self.tuples {
                        if c.as_str() == codec && tuple.accepted {
                            encoder.modes.push((*w, *h, *fps));
                        }
                    }
                }
                encoder
            })
            .collect()
    }
    fn matches(&self, v: &Value) -> bool {
        let Some(candidate) = selected(v) else {
            return false;
        };
        v["output"] == self.output
            && v["adapter"] == self.adapter
            && self.encoders.iter().any(|e| e == &candidate)
    }
    fn json(&self) -> Value {
        let baseline = self.selected();
        json!({"round":self.round,"output":self.output,"adapter":self.adapter,
            "implementation":baseline.implementation(),"hardware":baseline.hardware(),
            "hardware_reason":if baseline.hardware().is_none(){Some("固定后端映射未知")}else{None},
            "max_fps":baseline.max_fps(),
            "encoders":self.encoders.iter().map(|e| json!({"codec":codec_key(e.codec()),"implementation":e.implementation(),"hardware":e.hardware()})).collect::<Vec<_>>(),
            "level":"configure_and_idr","tuples":self.tuples.iter().map(|((codec,w,h,fps),t)| json!({"codec":codec,"width":w,"height":h,"fps":fps,"bit_depth":8,"hdr":false,"accepted":t.accepted,"stage":t.stage,"bitrate_bps":t.bitrate_bps})).collect::<Vec<_>>()})
    }
}
struct Pending {
    round: u64,
    output: String,
    identities: BTreeMap<String, (String, SelectedEncoder)>,
    count: usize,
    tuples: BTreeMap<(String, u32, u32, u32), Tuple>,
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
    pub fn ready_all(&self) -> Vec<SelectedEncoder> {
        self.table
            .as_ref()
            .map(ModeTable::selected_all)
            .unwrap_or_default()
    }
    pub fn selection_changed(&mut self, encoder: Option<&SelectedEncoder>) {
        if self
            .table
            .as_ref()
            .is_some_and(|t| t.encoders.iter().find(|e| e.codec() == VideoCodec::H264) != encoder)
        {
            self.invalidate("selected_backend_changed");
        }
    }
    pub fn supports_options(&self, o: &StreamOptions) -> bool {
        !self.retired
            && !self.failed()
            && o.bit_depth == 8
            && !o.hdr
            && (2000..=500000).contains(&o.bitrate_kbps)
            && self.table.as_ref().is_some_and(|t| {
                (o.codec == VideoCodec::H264
                    || t.encoders.iter().any(|encoder| {
                        encoder.codec() == o.codec && encoder.hardware() == Some(true)
                    }))
                    && t.tuples
                        .get(&(codec_key(o.codec).into(), o.width, o.height, o.fps))
                        .is_some_and(|x| x.accepted)
            })
    }
    pub fn live_encoder_bitrate(&mut self, kbps: u32) {
        if let Some(v) = self.stream.as_mut() {
            v["bitrate_bps"] = json!(u64::from(kbps) * 1000);
        }
    }
    pub fn encoder_bitrate_kbps(&self) -> Option<u32> {
        u32::try_from(
            self.stream
                .as_ref()?
                .get("bitrate_bps")?
                .as_u64()?
                .div_ceil(1000),
        )
        .ok()
    }
    pub fn matches_receipt(&self, r: &oreach_media_api::HostStreamReceiptV2) -> bool {
        !self.retired
            && !self.failed()
            && self.stream.as_ref().is_some_and(|v| {
                r.probe_round == Some(self.latest_round)
                    && v["revision"].as_u64() == Some(r.config_revision.get())
                    && v["encoder"].as_str().is_some_and(|encoder| {
                        let codec = v["codec"].as_str();
                        matches!((codec, encoder), (Some("h264"), "libx264"))
                            || codec.is_some_and(|codec| encoder.starts_with(&format!("{codec}_")))
                    })
                    && v["encoder"] == r.encoder
                    && v["backend"] == r.backend
                    && v["width"].as_u64() == r.actual.width.map(u64::from)
                    && v["height"].as_u64() == r.actual.height.map(u64::from)
                    && v["fps_num"].as_u64() == r.actual.fps_num.map(u64::from)
                    && v["fps_den"].as_u64() == r.actual.fps_den.map(u64::from)
                    && v["bitrate_bps"].as_u64() == r.actual.encoder_bitrate_bps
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
        json!({"round":self.latest_round,"pending":self.probing(),"failure":if self.failed(){Some(self.failure.unwrap_or("probe_timeout"))}else{None},"table":self.table.as_ref().map(ModeTable::json),"stream":self.stream})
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
        let Some((stream, mut v)) = parsed else {
            self.invalidate("malformed_evidence");
            return;
        };
        // Legacy evidence may omit codec only when its actual encoder is explicitly H264.
        if matches!(v["event"].as_str(), Some("tuple" | "configured"))
            && v.get("codec").is_none()
            && v["encoder"]
                .as_str()
                .is_some_and(|name| name.starts_with("h264_") || name == "libx264")
        {
            v["codec"] = json!("h264");
        }
        if stream && self.awaiting_probe && v["event"] != "failed" {
            return;
        }
        let Some(round) = v["round"].as_u64().filter(|r| *r > 0) else {
            self.invalidate("invalid_round");
            return;
        };
        if round < self.latest_round {
            return;
        }
        let ok = if stream {
            self.stream_event(round, &v)
        } else {
            self.probe_event(round, &v)
        };
        if !ok {
            self.latest_round = self.latest_round.max(round);
            self.invalidate("invalid_or_incomplete_evidence");
        }
    }
    fn probe_event(&mut self, round: u64, v: &Value) -> bool {
        match v["event"].as_str() {
            Some("begin") => {
                if round <= self.latest_round
                    || !keys(v, &["event", "round", "output", "count"], &[])
                    || !v["count"]
                        .as_u64()
                        .is_some_and(|n| (5..=975).contains(&n) && n % 5 == 0)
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
                    identities: BTreeMap::new(),
                    count: v["count"].as_u64().unwrap() as usize,
                    tuples: BTreeMap::new(),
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
                let Some((w, h, fps)) = tuple_index(v) else {
                    return false;
                };
                let Some(codec) = v["codec"].as_str().filter(|c| parse_codec(c).is_some()) else {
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
                let key = (codec.to_string(), w, h, fps);
                if round != p.round
                    || v["output"] != p.output
                    || p.tuples.contains_key(&key)
                    || p.tuples.len() >= p.count
                {
                    return false;
                }
                if !adapter.is_empty()
                    && p.identities
                        .values()
                        .any(|(previous, _)| previous != adapter)
                {
                    return false;
                }
                if let Some((old_adapter, old_encoder)) = p.identities.get(codec) {
                    if old_encoder != &encoder || (!adapter.is_empty() && old_adapter != adapter) {
                        return false;
                    }
                } else if !adapter.is_empty() {
                    p.identities.insert(codec.into(), (adapter.into(), encoder));
                }
                p.tuples.insert(
                    key,
                    Tuple {
                        accepted,
                        stage: stage.into(),
                        bitrate_bps: bitrate,
                    },
                );
                true
            }
            Some("end") => {
                if !keys(
                    v,
                    &["event", "round", "count", "complete", "baseline"],
                    &[END_IDENTITY],
                ) || v["complete"] != true
                    || v["baseline"] != true
                {
                    return false;
                }
                let Some(p) = self.pending.take() else {
                    return false;
                };
                let Some((adapter, h264)) = p.identities.get("h264").cloned() else {
                    return false;
                };
                let Some(end_encoder) = SelectedEncoder::from_probe(&format!(
                    "{} [{}]",
                    v["encoder"].as_str().unwrap_or(""),
                    v["backend"].as_str().unwrap_or("")
                )) else {
                    return false;
                };
                let full = p.tuples.keys().all(|(codec, w, h, _)| {
                    RATES
                        .iter()
                        .all(|fps| p.tuples.contains_key(&(codec.clone(), *w, *h, *fps)))
                });
                let baseline = p
                    .tuples
                    .iter()
                    .any(|((codec, _, _, fps), t)| codec == "h264" && *fps == 30 && t.accepted);
                if p.started.elapsed() >= Duration::from_secs(30)
                    || round != p.round
                    || v["output"] != p.output
                    || v["adapter"] != adapter
                    || end_encoder != h264
                    || v["count"].as_u64() != Some(p.count as u64)
                    || p.tuples.len() != p.count
                    || !full
                    || !baseline
                {
                    return false;
                }
                let encoders = p.identities.values().map(|(_, e)| e.clone()).collect();
                self.table = Some(ModeTable {
                    round,
                    output: p.output,
                    adapter,
                    encoders,
                    tuples: p.tuples,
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
        let Some(rev) = v["revision"].as_u64().filter(|r| *r > 0) else {
            return false;
        };
        if rev < self.revision {
            return true;
        }
        match v["event"].as_str() {
            Some("begin") => {
                if !keys(v, &["event", "round", "revision"], &[])
                    || rev <= self.revision
                    || self.table.is_none()
                {
                    return false;
                }
                self.revision = rev;
                self.stream_pending = Some(rev);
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
                ) || self.stream_pending != Some(rev)
                    || v["stage"] != "session_created"
                {
                    return false;
                }
                let Some(table) = &self.table else {
                    return false;
                };
                let Some((w, h, fps)) = tuple_index(v) else {
                    return false;
                };
                let Some(codec) = v["codec"].as_str() else {
                    return false;
                };
                let Some(den) = v["fps_den"].as_u64().filter(|d| *d > 0 && *d <= 1001) else {
                    return false;
                };
                if !table.matches(v)
                    || !table
                        .tuples
                        .get(&(codec.into(), w, h, fps))
                        .is_some_and(|t| t.accepted)
                    || v["fps_num"].as_u64() != Some(u64::from(fps) * den)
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
fn codec_key(c: VideoCodec) -> &'static str {
    match c {
        VideoCodec::H264 => "h264",
        VideoCodec::Hevc => "hevc",
        VideoCodec::Av1 => "av1",
    }
}
fn parse_codec(c: &str) -> Option<VideoCodec> {
    match c {
        "h264" => Some(VideoCodec::H264),
        "hevc" => Some(VideoCodec::Hevc),
        "av1" => Some(VideoCodec::Av1),
        _ => None,
    }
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
                    .is_some_and(|(h, l)| h.parse::<i32>().is_ok() && l.parse::<u32>().is_ok()))
    })
}
fn selected(v: &Value) -> Option<SelectedEncoder> {
    SelectedEncoder::for_codec(
        parse_codec(v["codec"].as_str()?)?,
        &format!("{} [{}]", v["encoder"].as_str()?, v["backend"].as_str()?),
    )
}
fn tuple_index(v: &Value) -> Option<(u32, u32, u32)> {
    let dim = |k: &str| {
        v[k].as_u64()
            .filter(|n| (1..=8192).contains(n))
            .map(|n| n as u32)
    };
    let fps = u32::try_from(v["fps"].as_u64()?).ok()?;
    if v["bit_depth"] != 8 || v["hdr"] != false || !RATES.contains(&fps) {
        return None;
    }
    Some((dim("width")?, dim("height")?, fps))
}

#[cfg(test)]
#[path = "../../../../tests/media/windows-host/stream_modes.rs"]
mod tests;
