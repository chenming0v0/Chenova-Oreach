// SPDX-License-Identifier: AGPL-3.0-only
use crate::{native::error, sink::State, WindowsSinkFactory};
use oreach_media_api::*;
use serde_json::{json, Value};
use std::{
    num::NonZeroU64,
    sync::{Arc, Mutex},
};

struct Reservation {
    ticket: ObservationTicket,
    claimed: bool,
}
struct Active {
    context: MediaContext,
    ticket: Option<ObservationTicket>,
    state: Arc<Mutex<State>>,
}
#[derive(Default)]
struct Ledger {
    next: u64,
    reservation: Option<Reservation>,
    creating: bool,
    active: Option<Active>,
    volume: Option<(MediaContext, u32)>,
}
/// 与实际DLL factory共用登记表；只有create返回的owner可以消费预约。
#[derive(Default)]
pub(crate) struct ObservationRegistry {
    ledger: Mutex<Ledger>,
}
fn stale() -> MediaError {
    error(
        MediaErrorCode::StaleHandle,
        MediaStage::Decode,
        "流观察预约不属于当前native owner",
    )
}
fn busy() -> MediaError {
    error(
        MediaErrorCode::Busy,
        MediaStage::Stop,
        "旧Windows sink尚未销毁并释放pin",
    )
}
impl ObservationRegistry {
    pub fn begin(&self, context: &MediaContext, initial_volume: u32) -> MediaResult<Creation<'_>> {
        let mut ledger = self.ledger.lock().unwrap();
        if ledger.active.is_some() || ledger.creating {
            return Err(busy());
        }
        if let Some(r) = &mut ledger.reservation {
            if r.claimed || &r.ticket.key().context != context {
                return Err(stale());
            }
            r.claimed = true;
        }
        ledger.creating = true;
        if ledger.volume.as_ref().is_none_or(|(c, _)| c != context) {
            ledger.volume = Some((context.clone(), initial_volume));
        }
        Ok(Creation {
            registry: self,
            context: context.clone(),
            bound: false,
        })
    }
    pub fn closed(&self, state: &Arc<Mutex<State>>) {
        let mut ledger = self.ledger.lock().unwrap();
        if ledger
            .active
            .as_ref()
            .is_some_and(|a| Arc::ptr_eq(&a.state, state))
        {
            ledger.active = None;
        }
    }
    pub fn volume(
        &self,
        media: u64,
        generation: u64,
        percent: u32,
        apply: impl FnOnce() -> MediaResult<()>,
    ) -> MediaResult<()> {
        if percent > 100 {
            return Err(error(
                MediaErrorCode::InvalidInput,
                MediaStage::Audio,
                "音量超出0到100",
            ));
        }
        let mut ledger = self.ledger.lock().unwrap();
        let (context, _) = ledger
            .volume
            .as_ref()
            .filter(|(c, _)| c.media_id.0.get() == media && c.generation.0.get() == generation)
            .ok_or_else(stale)?;
        let context = context.clone();
        if ledger.active.is_some() {
            apply()?;
        }
        ledger.volume = Some((context, percent));
        Ok(())
    }
    pub fn restore_volume(&self, apply: impl FnOnce(u32) -> MediaResult<()>) -> MediaResult<()> {
        let ledger = self.ledger.lock().unwrap();
        apply(ledger.volume.as_ref().ok_or_else(stale)?.1)
    }
    fn arm(&self, key: StreamKey) -> MediaResult<ObservationTicket> {
        let mut ledger = self.ledger.lock().unwrap();
        if ledger.active.is_some() || ledger.creating {
            return Err(busy());
        }
        if let Some(r) = &ledger.reservation {
            return if !r.claimed && r.ticket.key() == &key {
                Ok(r.ticket.clone())
            } else {
                Err(busy())
            };
        }
        ledger.next = ledger.next.checked_add(1).ok_or_else(stale)?;
        let ticket =
            ObservationTicket::reserved(key, NonZeroU64::new(ledger.next).ok_or_else(stale)?);
        ledger.reservation = Some(Reservation {
            ticket: ticket.clone(),
            claimed: false,
        });
        Ok(ticket)
    }
    fn lookup(&self, ticket: &ObservationTicket) -> MediaResult<Option<Arc<Mutex<State>>>> {
        let ledger = self.ledger.lock().unwrap();
        let r = ledger
            .reservation
            .as_ref()
            .filter(|r| &r.ticket == ticket)
            .ok_or_else(stale)?;
        match &ledger.active {
            Some(a) if a.ticket.as_ref() == Some(ticket) && a.context == ticket.key().context => {
                Ok(Some(a.state.clone()))
            }
            None if !r.claimed || ledger.creating => Ok(None),
            _ => Err(stale()),
        }
    }
    fn retire(&self, ticket: ObservationTicket) -> MediaResult<()> {
        let mut ledger = self.ledger.lock().unwrap();
        if ledger
            .reservation
            .as_ref()
            .is_none_or(|r| r.ticket != ticket)
        {
            return Err(stale());
        }
        if ledger.active.is_some() || ledger.creating {
            return Err(busy());
        }
        ledger.reservation = None;
        Ok(())
    }
}
pub(crate) struct Creation<'a> {
    registry: &'a ObservationRegistry,
    context: MediaContext,
    bound: bool,
}
impl Creation<'_> {
    pub fn bind(&mut self, state: Arc<Mutex<State>>) {
        let mut ledger = self.registry.ledger.lock().unwrap();
        let ticket = ledger.reservation.as_ref().map(|r| r.ticket.clone());
        ledger.active = Some(Active {
            context: self.context.clone(),
            ticket,
            state,
        });
        ledger.creating = false;
        self.bound = true;
    }
}
impl Drop for Creation<'_> {
    fn drop(&mut self) {
        if !self.bound {
            self.registry.ledger.lock().unwrap().creating = false;
        }
    }
}
impl ClientStreamObservation for WindowsSinkFactory {
    fn supported(&self) -> bool {
        self.library.observation.is_some()
    }
    fn arm(&self, key: StreamKey) -> MediaResult<ObservationTicket> {
        if !self.supported() {
            return Err(error(
                MediaErrorCode::Unsupported,
                MediaStage::Decode,
                "Windows DLL缺少私有输出观察getter",
            ));
        }
        self.library.observations.arm(key)
    }
    fn read(&self, ticket: &ObservationTicket) -> MediaResult<Option<DecoderObservation>> {
        let Some(state) = self.library.observations.lookup(ticket)? else {
            return Ok(None);
        };
        // lookup释放登记锁后才拿owner锁；close在同一owner锁下destroy，旧快照不能穿过销毁。
        let state = state.lock().unwrap();
        if state.handle == 0 {
            return Err(stale());
        }
        project(
            ticket,
            state.handle,
            self.library.observe_owner(state.handle)?,
        )
    }
    fn retire(&self, ticket: ObservationTicket) -> MediaResult<()> {
        self.library.observations.retire(ticket)
    }
}
fn fields(v: &Value, names: &[&str]) -> bool {
    v.as_object()
        .is_some_and(|o| o.len() == names.len() && names.iter().all(|n| o.contains_key(*n)))
}
fn project(
    ticket: &ObservationTicket,
    owner: u64,
    v: Value,
) -> MediaResult<Option<DecoderObservation>> {
    let context = &ticket.key().context;
    if !fields(
        &v,
        &[
            "schema_version",
            "owner",
            "native_context",
            "decoder_serial",
            "decoder",
            "first_presented",
        ],
    ) || v["schema_version"] != 2
        || v["owner"].as_u64() != Some(owner)
        || v["native_context"]
            != json!({"media_id":context.media_id,"wire_media_id":context.wire_media_id,"generation":context.generation})
        || v["decoder_serial"].as_u64().is_none_or(|s| s == 0)
    {
        return Err(stale());
    }
    if v["decoder"].is_null() {
        return if v["first_presented"].is_null() {
            Ok(None)
        } else {
            Err(stale())
        };
    }
    let mut decoder = v["decoder"].clone();
    if !fields(
        &decoder,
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
    ) || decoder["source"] != "avcodec_receive_frame"
    {
        return Err(stale());
    }
    decoder["sink_instance"] = json!(owner);
    decoder["decoder_serial"] = v["decoder_serial"].clone();
    let decoder: DecoderOutputV2 = serde_json::from_value(decoder).map_err(|_| stale())?;
    if decoder.visible_width == 0
        || decoder.visible_height == 0
        || decoder.visible_width > decoder.coded_width
        || decoder.visible_height > decoder.coded_height
        || decoder.coded_width > 32767
        || decoder.coded_height > 32767
        || decoder.implementation.is_empty()
    {
        return Err(error(
            MediaErrorCode::DecoderUnavailable,
            MediaStage::Decode,
            "真实decoder输出尺寸无效",
        ));
    }
    let first_presented = if v["first_presented"].is_null() {
        None
    } else {
        let mut p = v["first_presented"].clone();
        if !fields(&p, &["frame_index", "pts_us", "monotonic_us"]) {
            return Err(stale());
        }
        p["sink_instance"] = json!(owner);
        p["decoder_serial"] = v["decoder_serial"].clone();
        let p: FirstPresentedV2 = serde_json::from_value(p).map_err(|_| stale())?;
        if p.frame_index != decoder.frame_index || p.pts_us != decoder.pts_us || p.monotonic_us == 0
        {
            return Err(stale());
        }
        Some(p)
    };
    Ok(Some(DecoderObservation {
        ticket: ticket.clone(),
        decoder,
        first_presented,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn key(revision: u64) -> StreamKey {
        StreamKey {
            context: MediaContext {
                media_id: MediaSessionId(NonZeroU64::new(42).unwrap()),
                wire_media_id: WireMediaId(NonZeroU64::new(77).unwrap()),
                session_id: "approved".into(),
                generation: Generation(NonZeroU64::new(1).unwrap()),
            },
            request_id: None,
            revision: NonZeroU64::new(revision).unwrap(),
        }
    }
    fn snapshot(owner: u64) -> Value {
        json!({"schema_version":2,"owner":owner,"native_context":{"media_id":42,"wire_media_id":77,"generation":1},"decoder_serial":3,
            "decoder":{"source":"avcodec_receive_frame","frame_index":0,"pts_us":u64::MAX,"coded_width":1280,"coded_height":736,
                "visible_width":1280,"visible_height":720,"implementation":"moonlight-h264-software"},
            "first_presented":{"frame_index":0,"pts_us":u64::MAX,"monotonic_us":9}})
    }
    #[test]
    fn getter_keeps_unsigned_identity_crop_and_same_frame() {
        let t = ObservationTicket::reserved(key(2), NonZeroU64::new(1).unwrap());
        let o = project(&t, 19, snapshot(19)).unwrap().unwrap();
        assert_eq!(o.decoder.pts_us, u64::MAX);
        assert_eq!(o.decoder.frame_index, 0);
        assert_eq!(o.decoder.visible_height, 720);
        assert_eq!(o.decoder.coded_height, 736);
        assert_eq!(o.first_presented.unwrap().decoder_serial.get(), 3);
        let mut wrong = snapshot(19);
        wrong["first_presented"]["frame_index"] = json!(9);
        assert!(project(&t, 19, wrong).is_err());
        assert!(project(&t, 20, snapshot(19)).is_err());
    }
    #[test]
    fn recovery_empty_is_pending_and_foreign_context_rejected() {
        let t = ObservationTicket::reserved(key(2), NonZeroU64::new(1).unwrap());
        let mut v = snapshot(19);
        v["decoder"] = Value::Null;
        v["first_presented"] = Value::Null;
        assert!(project(&t, 19, v.clone()).unwrap().is_none());
        v["native_context"]["generation"] = json!(2);
        assert!(project(&t, 19, v).is_err());
    }
    #[test]
    fn old_ticket_cannot_claim_another_created_owner() {
        let registry = ObservationRegistry::default();
        let first = registry.arm(key(1)).unwrap();
        let mut creation = registry.begin(&key(1).context, 0).unwrap();
        let state = Arc::new(Mutex::new(State {
            handle: 19,
            pin: None,
            input: None,
        }));
        creation.bind(state.clone());
        assert!(registry.arm(key(2)).is_err());
        assert!(registry.retire(first.clone()).is_err());
        state.lock().unwrap().handle = 0;
        registry.closed(&state);
        registry.retire(first.clone()).unwrap();
        let next = registry.arm(key(2)).unwrap();
        assert_ne!(next.reservation(), first.reservation());
        assert!(registry.lookup(&first).is_err());
        assert!(registry.lookup(&next).unwrap().is_none());
    }
    #[test]
    fn failed_create_is_not_rebound_and_volume_survives_same_target() {
        let registry = ObservationRegistry::default();
        let t = registry.arm(key(1)).unwrap();
        {
            let _failed = registry.begin(&key(1).context, 0).unwrap();
        }
        assert!(registry.begin(&key(1).context, 0).is_err());
        registry.retire(t).unwrap();
        registry
            .volume(42, 1, 57, || panic!("没有owner时不能调用native"))
            .unwrap();
        let _next = registry.begin(&key(2).context, 0).unwrap();
        registry
            .restore_volume(|v| {
                assert_eq!(v, 57);
                Ok(())
            })
            .unwrap();
    }
}
