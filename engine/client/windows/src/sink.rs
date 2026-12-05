// SPDX-License-Identifier: AGPL-3.0-only
use crate::{native::*, PlatformPin, SurfaceRegistry, WindowsMediaLibrary};
use oreach_media_api::{native as n, *};
use oreach_media_client::{NativeSinkFactory, NativeSinkOwner};
use std::{
    ffi::c_void,
    mem::size_of,
    panic::{catch_unwind, AssertUnwindSafe},
    path::Path,
    sync::{Arc, Mutex},
};

pub trait InputDispatcher: Send + Sync {
    fn dispatch(&self, request: InputBatchRequest) -> MediaResult<()>;
}
#[derive(Clone, Copy, Default)]
pub struct WindowsSinkOptions {
    pub prefer_d3d11va: bool,
    pub native_input: bool,
    pub initial_audio_volume: u32,
}
pub(crate) struct InputState {
    dispatcher: Arc<dyn InputDispatcher>,
    media: MediaSessionId,
    generation: Generation,
}
pub struct WindowsSinkFactory {
    pub library: Arc<WindowsMediaLibrary>,
    pub registry: Arc<SurfaceRegistry>,
    pub options: WindowsSinkOptions,
    pub input: Option<Arc<dyn InputDispatcher>>,
}
pub(crate) struct State {
    pub handle: u64,
    pub pin: Option<PlatformPin>,
    pub input: Option<Box<InputState>>,
}
pub struct WindowsSinks {
    pub(crate) library: Arc<WindowsMediaLibrary>,
    pub(crate) state: Arc<Mutex<State>>,
    pub(crate) video: n::VideoSink,
    pub(crate) audio: n::AudioSink,
    pub(crate) context: n::Context,
}
// 原生表仅按冻结合同调用；状态锁串行化 close 与 Rust trait 入口。
unsafe impl Send for WindowsSinks {}
unsafe impl Sync for WindowsSinks {}
impl WindowsSinkFactory {
    pub fn set_volume(&self, media_id: u64, generation: u64, percent: u32) -> MediaResult<()> {
        self.library
            .observations
            .volume(media_id, generation, percent, || {
                self.library.set_volume(media_id, generation, percent)
            })
    }
    /// # Safety
    /// events.userdata 必须存活到 client_stop 和 owner.close 成功；回调不可重入销毁。
    pub unsafe fn create_owned(
        &self,
        surface: SurfaceId,
        context: &MediaContext,
        options: &StreamOptions,
        events: n::Events,
    ) -> MediaResult<WindowsSinks> {
        let mut creation = self
            .library
            .observations
            .begin(context, self.options.initial_audio_volume)?;
        let pin = self.registry.acquire(surface)?;
        let native_context = n::Context {
            abi_version: 1,
            struct_size: size_of::<n::Context>() as u32,
            media_id: context.media_id.0.get(),
            wire_media_id: context.wire_media_id.0.get(),
            generation: context.generation.0.get(),
        };
        let mut video: n::VideoSink = std::mem::zeroed();
        video.abi_version = 1;
        video.struct_size = size_of::<n::VideoSink>() as u32;
        let mut audio: n::AudioSink = std::mem::zeroed();
        audio.abi_version = 1;
        audio.struct_size = size_of::<n::AudioSink>() as u32;
        let mut handle = 0;
        checked(|e| {
            (self.library.create)(
                &pin.binding,
                &native_context,
                &events,
                &mut handle,
                &mut video,
                &mut audio,
                e,
            )
        })?;
        let mut input = self.input.as_ref().map(|dispatcher| {
            Box::new(InputState {
                dispatcher: dispatcher.clone(),
                media: context.media_id,
                generation: context.generation,
            })
        });
        let userdata = input.as_mut().map_or(std::ptr::null_mut(), |i| {
            &mut **i as *mut InputState as *mut c_void
        });
        let owner = WindowsSinks {
            library: self.library.clone(),
            state: Arc::new(Mutex::new(State {
                handle,
                pin: Some(pin),
                input,
            })),
            video,
            audio,
            context: native_context,
        };
        creation.bind(owner.state.clone());
        if let Err(e) = checked(|e| {
            (self.library.options)(
                handle,
                u32::from(self.options.prefer_d3d11va),
                u32::from(options.audio == AudioMode::Muted),
                u32::from(self.options.native_input),
                self.input.as_ref().map(|_| input_callback as InputCallback),
                userdata,
                e,
            )
        }) {
            owner.close()?;
            return Err(e);
        }
        if let Err(e) = self.library.observations.restore_volume(|volume| {
            self.library
                .set_volume(context.media_id.0.get(), context.generation.0.get(), volume)
        }) {
            owner.close()?;
            return Err(e);
        }
        Ok(owner)
    }
}
impl NativeSinkFactory for WindowsSinkFactory {
    fn capabilities(&self) -> RoleCapabilities {
        self.capabilities_for_size(1280, 720)
    }
    fn capabilities_for_size(&self, width: u32, height: u32) -> RoleCapabilities {
        self.library
            .capabilities_for_size(width, height)
            .unwrap_or_else(|reason| RoleCapabilities {
                compiled: true,
                available: false,
                reason: Some(reason),
                permissions: vec![],
                max_sessions: 1,
                codecs: vec![],
                input: InputCapabilities {
                    relative_mouse: false,
                    absolute_mouse: false,
                    mouse_buttons: false,
                    scroll: false,
                    raw_keyboard: false,
                    text: false,
                    touch: false,
                    tap: false,
                    drag: false,
                    global_back: false,
                    global_home: false,
                    requires_accessibility: false,
                },
                audio: AudioCapabilities {
                    playback: false,
                    system_capture: false,
                    modes: vec![AudioMode::Muted],
                    sample_rates: vec![],
                },
                displays: vec![],
            })
    }
    fn create(
        &self,
        surface: SurfaceId,
        context: &MediaContext,
        options: &StreamOptions,
        events: n::Events,
    ) -> MediaResult<Box<dyn NativeSinkOwner>> {
        // NativeSinkFactory 调用方遵循其回调存活合同。
        unsafe {
            self.create_owned(surface, context, options, events)
                .map(|o| Box::new(o) as Box<dyn NativeSinkOwner>)
        }
    }
}
unsafe impl NativeSinkOwner for WindowsSinks {
    fn video(&self) -> n::VideoSink {
        self.video
    }
    fn audio(&self) -> n::AudioSink {
        self.audio
    }
    fn close(&self) -> MediaResult<()> {
        let mut state = self.state.lock().map_err(|_| {
            error(
                MediaErrorCode::Internal,
                MediaStage::Stop,
                "Windows sink 状态锁损坏",
            )
        })?;
        if state.handle != 0 {
            checked(|e| unsafe { (self.library.destroy)(state.handle, e) })?;
            state.handle = 0;
        }
        if let Some(pin) = state.pin.as_mut() {
            pin.release()?;
        }
        state.pin = None;
        state.input = None;
        self.library.observations.closed(&self.state);
        Ok(())
    }
}
impl WindowsSinks {
    pub fn readback(&self, path: &Path) -> MediaResult<()> {
        let state = self.state.lock().map_err(|_| {
            error(
                MediaErrorCode::Internal,
                MediaStage::Present,
                "Windows sink 状态锁损坏",
            )
        })?;
        let text = path.to_str().ok_or_else(|| {
            error(
                MediaErrorCode::InvalidInput,
                MediaStage::Present,
                "截图路径必须是 Unicode",
            )
        })?;
        checked(|e| unsafe { (self.library.readback)(state.handle, &bytes(text.as_bytes()), e) })
            .map(|_| ())
    }
}
impl Drop for WindowsSinks {
    fn drop(&mut self) {
        if self.close().is_err() {
            // 活跃回调不能因误用 Drop 而卸载 DLL/释放 pin；保留资源供进程终结回收。
            if let Ok(mut state) = self.state.lock() {
                if let Some(pin) = state.pin.take() {
                    std::mem::forget(pin);
                }
                if let Some(input) = state.input.take() {
                    std::mem::forget(input);
                }
            }
            std::mem::forget(self.library.clone());
        }
    }
}
unsafe extern "C" fn input_callback(
    user: *mut c_void,
    request: *const n::Bytes,
    _: *mut n::Error,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(state) = (user as *const InputState).as_ref() else {
            return n::INVALID_INPUT;
        };
        let Some(b) = request.as_ref() else {
            return n::INVALID_INPUT;
        };
        if b.abi_version != 1
            || b.struct_size != size_of::<n::Bytes>() as u32
            || b.len == 0
            || b.len > 65536
            || b.data.is_null()
        {
            return n::INVALID_INPUT;
        }
        let Ok(request) = serde_json::from_slice::<InputBatchRequest>(std::slice::from_raw_parts(
            b.data,
            b.len as usize,
        )) else {
            return n::INVALID_INPUT;
        };
        if request.media_id != state.media
            || request.generation != state.generation
            || request.validate().is_err()
        {
            return n::INVALID_INPUT;
        }
        state
            .dispatcher
            .dispatch(request)
            .map_or(n::NATIVE_FAILURE, |_| n::OK)
    }))
    .unwrap_or(n::INTERNAL)
}
