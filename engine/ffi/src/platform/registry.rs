// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use oreach_core::media::{MediaManager, PlatformAccess, PlatformHold};
use oreach_media_api::*;
use rand_core::{OsRng, RngCore};
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex, OnceLock, Weak,
    },
};
static REGISTRIES: OnceLock<Mutex<HashMap<u64, Arc<PlatformRegistry>>>> = OnceLock::new();
fn registries() -> &'static Mutex<HashMap<u64, Arc<PlatformRegistry>>> {
    REGISTRIES.get_or_init(Default::default)
}
static IDS: AtomicU64 = AtomicU64::new(1);
fn id() -> u64 {
    IDS.fetch_update(Ordering::Relaxed, Ordering::Relaxed, |v| v.checked_add(1))
        .expect("平台注册ID耗尽")
}
struct Entry {
    object: Object,
    valid: AtomicBool,
    capture: bool,
}
struct State {
    entries: HashMap<u64, Arc<Entry>>,
    pins: HashMap<u64, Arc<Entry>>,
    closing: bool,
}
pub struct PlatformRegistry {
    token: u64,
    state: Mutex<State>,
    notify: Mutex<Option<MediaManager>>,
}
impl PlatformRegistry {
    pub fn new() -> MediaResult<Arc<Self>> {
        let mut registries = registries().lock().unwrap();
        let token = loop {
            let mut bytes = [0; 8];
            OsRng
                .try_fill_bytes(&mut bytes)
                .map_err(|_| error(MediaErrorCode::Io, "系统随机源不可用"))?;
            let token = u64::from_ne_bytes(bytes);
            if token != 0 && !registries.contains_key(&token) {
                break token;
            }
        };
        let registry = Arc::new(Self {
            token,
            state: Mutex::new(State {
                entries: HashMap::new(),
                pins: HashMap::new(),
                closing: false,
            }),
            notify: Mutex::new(None),
        });
        registries.insert(token, registry.clone());
        Ok(registry)
    }
    pub fn token(&self) -> u64 {
        self.token
    }
    /// registry保留管理器直到显式shutdown成功，避免FFI对象析构后失去重试资源所有权。
    pub fn attach(&self, manager: MediaManager) {
        *self.notify.lock().unwrap() = Some(manager);
    }
    pub(super) fn lookup(token: u64) -> MediaResult<Arc<Self>> {
        registries()
            .lock()
            .unwrap()
            .get(&token)
            .cloned()
            .ok_or_else(|| error(MediaErrorCode::Unauthorized, "平台注册token已失效"))
    }
    pub(super) unsafe fn register(
        &self,
        r: &native::PlatformRegistration,
        capture: bool,
    ) -> MediaResult<u64> {
        let object = Object::register(r, capture)?;
        let mut state = self.state.lock().unwrap();
        if state.closing {
            return Err(error(MediaErrorCode::StaleHandle, "平台注册正在关闭"));
        }
        if state.entries.len() >= 64 {
            return Err(error(MediaErrorCode::Busy, "平台注册数量已达上限"));
        }
        let id = id();
        state.entries.insert(
            id,
            Arc::new(Entry {
                object,
                valid: AtomicBool::new(true),
                capture,
            }),
        );
        Ok(id)
    }
    pub(super) fn acquire(
        &self,
        id: u64,
        capture: bool,
    ) -> MediaResult<(u64, native::PlatformBinding)> {
        let mut state = self.state.lock().unwrap();
        if state.closing {
            return Err(error(MediaErrorCode::StaleHandle, "平台注册已关闭新引用"));
        }
        let entry = state
            .entries
            .get(&id)
            .cloned()
            .ok_or_else(|| error(MediaErrorCode::StaleHandle, "平台ID不存在"))?;
        if entry.capture != capture || !entry.valid.load(Ordering::Acquire) || !entry.object.valid()
        {
            return Err(error(
                MediaErrorCode::StaleHandle,
                "平台对象类型不匹配或已撤销",
            ));
        }
        if state.pins.len() >= 256 {
            return Err(error(MediaErrorCode::Busy, "平台pin数量已达上限"));
        }
        let pin = id_next();
        let binding = entry.object.binding();
        state.pins.insert(pin, entry);
        Ok((pin, binding))
    }
    pub(super) fn release(&self, pin: u64) -> MediaResult<()> {
        let entry = self
            .state
            .lock()
            .unwrap()
            .pins
            .remove(&pin)
            .ok_or_else(|| error(MediaErrorCode::StaleHandle, "pin不存在或已经释放"))?;
        drop(entry);
        Ok(())
    }
    pub(super) fn unregister(&self, id: u64, capture: bool) -> MediaResult<()> {
        let (entry, busy) = {
            let state = self.state.lock().unwrap();
            let entry = state
                .entries
                .get(&id)
                .cloned()
                .ok_or_else(|| error(MediaErrorCode::StaleHandle, "平台ID已注销"))?;
            if entry.capture != capture {
                return Err(error(MediaErrorCode::StaleHandle, "平台ID类型不符"));
            }
            entry.valid.store(false, Ordering::Release);
            let busy = state.pins.values().any(|p| Arc::ptr_eq(p, &entry));
            (entry, busy)
        };
        let notify = self.notify.lock().unwrap().clone();
        if let Some(manager) = notify {
            manager.platform_lost(
                if capture {
                    None
                } else {
                    std::num::NonZeroU64::new(id).map(SurfaceId)
                },
                if capture {
                    std::num::NonZeroU64::new(id).map(CaptureId)
                } else {
                    None
                },
            );
        }
        if busy {
            return Err(error(
                MediaErrorCode::Busy,
                "对象已撤销，等待媒体stop/join及pin释放后重试",
            ));
        }
        entry.object.release()?;
        self.state.lock().unwrap().entries.remove(&id);
        Ok(())
    }
    pub fn begin_close(&self) {
        let mut state = self.state.lock().unwrap();
        state.closing = true;
        for entry in state.entries.values() {
            entry.valid.store(false, Ordering::Release);
        }
    }
    pub fn finish_close(&self) -> MediaResult<()> {
        let entries = {
            let mut state = self.state.lock().unwrap();
            state.closing = true;
            if !state.pins.is_empty() {
                return Err(error(MediaErrorCode::Busy, "仍有平台注册pin未释放"));
            }
            state.entries.values().cloned().collect::<Vec<_>>()
        };
        for entry in &entries {
            entry.object.release()?;
        }
        self.state.lock().unwrap().entries.clear();
        drop(entries);
        self.notify.lock().unwrap().take();
        registries().lock().unwrap().remove(&self.token);
        Ok(())
    }
    fn hold(&self, id: u64, capture: bool) -> MediaResult<Box<dyn PlatformHold>> {
        let registry = Self::lookup(self.token)?;
        let (pin, _) = registry.acquire(id, capture)?;
        let entry = registry.state.lock().unwrap().pins[&pin].clone();
        Ok(Box::new(Hold {
            registry: Arc::downgrade(&registry),
            entry,
            pin,
        }))
    }
}
fn id_next() -> u64 {
    id()
}
struct Hold {
    registry: Weak<PlatformRegistry>,
    entry: Arc<Entry>,
    pin: u64,
}
impl PlatformHold for Hold {
    fn validate(&self) -> MediaResult<()> {
        if self.entry.valid.load(Ordering::Acquire) && self.entry.object.valid() {
            Ok(())
        } else {
            Err(error(MediaErrorCode::StaleHandle, "平台对象已经失效"))
        }
    }
}
impl Drop for Hold {
    fn drop(&mut self) {
        if let Some(registry) = self.registry.upgrade() {
            let _ = registry.release(self.pin);
        }
    }
}
impl PlatformAccess for PlatformRegistry {
    fn surface(&self, id: SurfaceId) -> MediaResult<Box<dyn PlatformHold>> {
        self.hold(id.0.get(), false)
    }
    fn capture(&self, id: CaptureId) -> MediaResult<Box<dyn PlatformHold>> {
        self.hold(id.0.get(), true)
    }
}

#[cfg(target_os = "android")]
impl PlatformRegistry {
    pub(crate) fn validate_token(&self, token: u64) -> MediaResult<()> {
        if token != self.token || self.state.lock().unwrap().closing {
            return Err(error(
                MediaErrorCode::Unauthorized,
                "Android平台token已失效",
            ));
        }
        Ok(())
    }
    pub(crate) fn capture_capabilities(&self, capture: CaptureId) -> MediaResult<RoleCapabilities> {
        let (pin, binding) = self.acquire(capture.0.get(), true)?;
        let result = unsafe { super::android::capture_capabilities(&binding) };
        self.release(pin)?;
        result
    }
}
