// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    native::{bytes, checked, failure},
    registry::PlatformPin,
    AndroidMediaLibrary, SurfaceRegistry,
};
use oreach_media_api::{native as n, *};
use oreach_media_client::{NativeSinkFactory, NativeSinkOwner};
use std::{
    mem::size_of,
    sync::{Arc, Mutex},
};
#[derive(Clone, Default)]
pub struct AndroidSinkOptions {
    /// 云端 AVD 可指定 c2.android.avc.decoder；空值优先硬件低延迟实现。
    pub forced_codec: String,
}
pub struct AndroidSinkFactory {
    pub library: Arc<AndroidMediaLibrary>,
    pub registry: Arc<SurfaceRegistry>,
    pub options: AndroidSinkOptions,
}
pub(crate) struct State {
    pub(crate) handle: u64,
    pin: Option<PlatformPin>,
}
impl State {
    pub(crate) fn closed(&self) -> bool {
        self.handle == 0 && self.pin.is_none()
    }
}
struct AndroidSinks {
    library: Arc<AndroidMediaLibrary>,
    state: Arc<Mutex<State>>,
    video: n::VideoSink,
    audio: n::AudioSink,
}
// 表只交 common-c 按冻结合同调用，close 在 client_stop/cleanup 后串行执行。
unsafe impl Send for AndroidSinks {}
unsafe impl Sync for AndroidSinks {}
impl NativeSinkFactory for AndroidSinkFactory {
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
        if options.bit_depth != 8 || options.hdr {
            return Err(failure(
                MediaErrorCode::Unsupported,
                MediaStage::Decode,
                "Android sink 仅支持 SDR/8-bit",
            ));
        }
        if !matches!(
            options.codec,
            VideoCodec::H264 | VideoCodec::Hevc | VideoCodec::Av1
        ) {
            return Err(failure(
                MediaErrorCode::Unsupported,
                MediaStage::Decode,
                "Android sink 不支持所选视频编码",
            ));
        }
        let mut observations = self.library.observations.lock().unwrap();
        observations.before_create(context)?;
        let pin = self.registry.acquire(surface)?;
        let context = n::Context {
            abi_version: 1,
            struct_size: size_of::<n::Context>() as u32,
            media_id: context.media_id.0.get(),
            wire_media_id: context.wire_media_id.0.get(),
            generation: context.generation.0.get(),
        };
        let mut video: n::VideoSink = unsafe { std::mem::zeroed() };
        video.abi_version = 1;
        video.struct_size = size_of::<n::VideoSink>() as u32;
        let mut audio: n::AudioSink = unsafe { std::mem::zeroed() };
        audio.abi_version = 1;
        audio.struct_size = size_of::<n::AudioSink>() as u32;
        let mut handle = 0;
        checked(|e| unsafe {
            (self.library.create)(
                &pin.binding,
                &context,
                &events,
                &mut handle,
                &mut video,
                &mut audio,
                e,
            )
        })?;
        let mut owner = AndroidSinks {
            library: self.library.clone(),
            state: Arc::new(Mutex::new(State {
                handle,
                pin: Some(pin),
            })),
            video,
            audio,
        };
        observations.bind(handle, owner.state.clone());
        drop(observations);
        let codec = match options.codec {
            VideoCodec::H264 => "h264",
            VideoCodec::Hevc => "hevc",
            VideoCodec::Av1 => "av1",
        };
        let configured = checked(|e| unsafe {
            (self.library.options)(
                handle,
                u32::from(options.audio == AudioMode::Muted),
                &bytes(self.options.forced_codec.as_bytes()),
                e,
            )
        })
        .and_then(|()| {
            self.library.video_capabilities(
                handle,
                options.width,
                options.height,
                options.fps,
                codec,
            )
        });
        match configured {
            // factory 返回后协议立即复制此表，必须在此之前完成选项与能力配置。
            Ok(capabilities) => owner.video.capabilities = capabilities,
            Err(e) => {
                owner.close()?;
                return Err(e);
            }
        }
        Ok(Box::new(owner))
    }
}
unsafe impl NativeSinkOwner for AndroidSinks {
    fn video(&self) -> n::VideoSink {
        self.video
    }
    fn audio(&self) -> n::AudioSink {
        self.audio
    }
    fn close(&self) -> MediaResult<()> {
        let mut state = self.state.lock().map_err(|_| {
            failure(
                MediaErrorCode::Internal,
                MediaStage::Stop,
                "Android sink 状态锁损坏",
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
        Ok(())
    }
}
impl Drop for AndroidSinks {
    fn drop(&mut self) {
        if self.close().is_err() {
            // 未 join 的回调仍借用 Surface；误用 Drop 时不能提前释放 pin/卸载代码。
            if let Ok(mut state) = self.state.lock() {
                if let Some(pin) = state.pin.take() {
                    std::mem::forget(pin);
                }
            }
            std::mem::forget(self.library.clone());
        }
    }
}
