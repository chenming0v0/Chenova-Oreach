// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    native::{buffer, checked, failure},
    sink::{AndroidSinkFactory, State},
};
use oreach_media_api::*;
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    num::NonZeroU64,
    sync::{Arc, Mutex},
};

struct Reservation {
    ticket: ObservationTicket,
    binding: Option<(u64, Arc<Mutex<State>>)>,
}
#[derive(Default)]
pub(crate) struct ObservationRegistry {
    next: u64,
    pending: Option<u64>,
    entries: HashMap<u64, Reservation>,
    live: Option<Arc<Mutex<State>>>,
    last: Option<StreamKey>,
}
fn invalid(detail: &str) -> MediaError {
    failure(MediaErrorCode::StaleGeneration, MediaStage::Decode, detail)
}
impl ObservationRegistry {
    pub(crate) fn before_create(&self, context: &MediaContext) -> MediaResult<()> {
        if self
            .live
            .as_ref()
            .is_some_and(|s| !s.lock().unwrap().closed())
        {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Decode,
                "旧Android sink尚未完成回收",
            ));
        }
        if let Some(id) = self.pending {
            if &self.entries[&id].ticket.key().context != context {
                return Err(invalid("sink创建与预约上下文不匹配"));
            }
        }
        Ok(())
    }
    pub(crate) fn bind(&mut self, handle: u64, state: Arc<Mutex<State>>) {
        self.live = Some(state.clone());
        if let Some(id) = self.pending.take() {
            self.entries.get_mut(&id).unwrap().binding = Some((handle, state));
        }
    }
}
fn fields(value: &Value, names: &[&str]) -> MediaResult<()> {
    let object = value
        .as_object()
        .ok_or_else(|| invalid("观察字段不是对象"))?;
    if object.len() != names.len() || names.iter().any(|n| !object.contains_key(*n)) {
        return Err(invalid("原生观察含缺失或未知字段"));
    }
    Ok(())
}
fn observation(
    value: Value,
    ticket: &ObservationTicket,
    handle: u64,
) -> MediaResult<Option<DecoderObservation>> {
    fields(
        &value,
        &[
            "schema_version",
            "owner",
            "native_context",
            "decoder_serial",
            "decoder",
            "first_presented",
        ],
    )?;
    let context = &ticket.key().context;
    fields(
        &value["native_context"],
        &["media_id", "wire_media_id", "generation"],
    )?;
    if value["schema_version"] != 2
        || value["owner"].as_u64() != Some(handle)
        || value["native_context"]
            != json!({
        "media_id":context.media_id.0.get(),"wire_media_id":context.wire_media_id.0.get(),"generation":context.generation.0.get()})
    {
        return Err(invalid("原生观察不属于预约的sink或批准"));
    }
    let serial = value["decoder_serial"]
        .as_u64()
        .filter(|v| *v > 0)
        .ok_or_else(|| invalid("缺少decoder代次"))?;
    if value["decoder"].is_null() {
        if !value["first_presented"].is_null() {
            return Err(invalid("首帧缺少同帧输出证据"));
        }
        return Ok(None);
    }
    let mut decoded = value["decoder"].clone();
    fields(
        &decoded,
        &[
            "source",
            "frame_index",
            "pts_us",
            "coded_width",
            "coded_height",
            "visible_width",
            "visible_height",
            "implementation",
        ],
    )?;
    decoded["sink_instance"] = json!(handle);
    decoded["decoder_serial"] = json!(serial);
    let decoder: DecoderOutputV2 =
        serde_json::from_value(decoded).map_err(|_| invalid("decoder输出字段无效"))?;
    if decoder.source != DecoderOutputSourceV2::MediacodecOutputFormat
        || decoder.coded_width == 0
        || decoder.coded_height == 0
        || decoder.coded_width > 32767
        || decoder.coded_height > 32767
        || decoder.visible_width == 0
        || decoder.visible_height == 0
        || decoder.visible_width > decoder.coded_width
        || decoder.visible_height > decoder.coded_height
        || decoder.implementation.is_empty()
    {
        return Err(invalid("decoder实际尺寸或来源无效"));
    }
    let first_presented = if value["first_presented"].is_null() {
        None
    } else {
        let mut presented = value["first_presented"].clone();
        fields(&presented, &["frame_index", "pts_us", "monotonic_us"])?;
        presented["sink_instance"] = json!(handle);
        presented["decoder_serial"] = json!(serial);
        let frame: FirstPresentedV2 =
            serde_json::from_value(presented).map_err(|_| invalid("呈现身份无效"))?;
        if frame.frame_index != decoder.frame_index
            || frame.pts_us != decoder.pts_us
            || frame.monotonic_us == 0
        {
            return Err(invalid("呈现与实际输出不是同一帧"));
        }
        Some(frame)
    };
    Ok(Some(DecoderObservation {
        ticket: ticket.clone(),
        decoder,
        first_presented,
    }))
}
impl ClientStreamObservation for AndroidSinkFactory {
    fn supported(&self) -> bool {
        self.library.observation.is_some()
    }
    fn arm(&self, key: StreamKey) -> MediaResult<ObservationTicket> {
        if !self.supported() {
            return Err(failure(
                MediaErrorCode::Unsupported,
                MediaStage::Decode,
                "Android包缺少v2输出观察",
            ));
        }
        let mut registry = self.library.observations.lock().unwrap();
        if let Some(id) = registry.pending {
            let pending = &registry.entries[&id];
            return if pending.ticket.key() == &key {
                Ok(pending.ticket.clone())
            } else {
                Err(invalid("已有其他流预约"))
            };
        }
        registry.before_create(&key.context)?;
        if let Some(last) = registry
            .last
            .as_ref()
            .filter(|last| last.context == key.context)
        {
            if key.revision <= last.revision || key.request_id.is_none() {
                return Err(invalid("预约流代次没有推进"));
            }
        } else if key.revision.get() != 1 || key.request_id.is_some() {
            return Err(invalid("新批准必须从首流预约开始"));
        }
        registry.next = registry
            .next
            .checked_add(1)
            .ok_or_else(|| invalid("观察预约编号耗尽"))?;
        let reservation = NonZeroU64::new(registry.next).unwrap();
        let ticket = ObservationTicket::reserved(key.clone(), reservation);
        registry.pending = Some(reservation.get());
        registry.last = Some(key);
        registry.entries.insert(
            reservation.get(),
            Reservation {
                ticket: ticket.clone(),
                binding: None,
            },
        );
        Ok(ticket)
    }
    fn read(&self, ticket: &ObservationTicket) -> MediaResult<Option<DecoderObservation>> {
        let (handle, state) = {
            let registry = self.library.observations.lock().unwrap();
            let reservation = registry
                .entries
                .get(&ticket.reservation().get())
                .filter(|r| &r.ticket == ticket)
                .ok_or_else(|| invalid("观察预约已退休或属于另一factory"))?;
            match &reservation.binding {
                Some(binding) => binding.clone(),
                None => return Ok(None),
            }
        };
        // 与close共用同一个owner锁，destroy/pin释放不能穿过getter。
        let state = state.lock().unwrap();
        if state.handle != handle || state.closed() {
            return Err(invalid("观察sink已回收"));
        }
        let getter = self
            .library
            .observation
            .ok_or_else(|| invalid("缺少输出观察getter"))?;
        let mut bytes = vec![0; 65536];
        let mut out = buffer(&mut bytes);
        checked(|error| unsafe { getter(handle, &mut out, error) })?;
        if out.written > out.capacity {
            return Err(invalid("原生观察超出缓冲区"));
        }
        let value = serde_json::from_slice(&bytes[..out.written as usize])
            .map_err(|_| invalid("无效原生观察JSON"))?;
        observation(value, ticket, handle)
    }
    fn retire(&self, ticket: ObservationTicket) -> MediaResult<()> {
        let mut registry = self.library.observations.lock().unwrap();
        let id = ticket.reservation().get();
        let Some(reservation) = registry.entries.get(&id) else {
            return Ok(());
        };
        if reservation.ticket != ticket {
            return Err(invalid("观察退休身份不匹配"));
        }
        if reservation
            .binding
            .as_ref()
            .is_some_and(|(_, state)| !state.lock().unwrap().closed())
        {
            return Err(failure(
                MediaErrorCode::Busy,
                MediaStage::Stop,
                "sink或Surface pin尚未回收",
            ));
        }
        registry.entries.remove(&id);
        if registry.pending == Some(id) {
            registry.pending = None;
        }
        Ok(())
    }
}
