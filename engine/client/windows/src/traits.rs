// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    native::{bytes, checked, error},
    WindowsSinks,
};
use oreach_media_api::{native as n, *};
use std::{mem::size_of, sync::Arc};

pub struct WindowsVideoSink(pub Arc<WindowsSinks>);
pub struct WindowsAudioSink(pub Arc<WindowsSinks>);
impl WindowsSinks {
    pub(crate) fn with_live<T>(&self, call: impl FnOnce() -> MediaResult<T>) -> MediaResult<T> {
        let state = self.state.lock().map_err(|_| {
            error(
                MediaErrorCode::Internal,
                MediaStage::Request,
                "Windows sink 状态锁损坏",
            )
        })?;
        if state.handle == 0 {
            return Err(error(
                MediaErrorCode::StaleHandle,
                MediaStage::Request,
                "Windows sink 已关闭",
            ));
        }
        call()
    }
}
impl VideoSink for WindowsVideoSink {
    fn setup(&self, f: VideoFormat) -> MediaResult<()> {
        self.0.with_live(|| {
            let f = n::VideoFormat {
                abi_version: 1,
                struct_size: size_of::<n::VideoFormat>() as u32,
                codec: match f.codec {
                    VideoCodec::H264 => n::CODEC_H264,
                    VideoCodec::Hevc => n::CODEC_HEVC,
                    VideoCodec::Av1 => n::CODEC_AV1,
                },
                width: f.width,
                height: f.height,
                fps: f.fps,
                bit_depth: u32::from(f.bit_depth),
                hdr: u32::from(f.hdr),
                colorspace: f.colorspace,
                reserved: 0,
            };
            checked(|e| unsafe { (self.0.video.setup.unwrap())(self.0.video.userdata, &f, e) })
                .map(|_| ())
        })
    }
    fn start(&self) -> MediaResult<()> {
        self.0.with_live(|| {
            checked(|e| unsafe { (self.0.video.start.unwrap())(self.0.video.userdata, e) })
                .map(|_| ())
        })
    }
    fn submit(&self, u: VideoAccessUnit<'_>) -> MediaResult<VideoSubmit> {
        self.0.with_live(|| {
            let f = n::VideoFrame {
                abi_version: 1,
                struct_size: size_of::<n::VideoFrame>() as u32,
                context: self.0.context,
                bytes: bytes(u.bytes),
                frame_index: u.frame_index,
                pts_us: u.pts_us,
                receive_monotonic_us: u.receive_monotonic_us,
                enqueue_monotonic_us: u.enqueue_monotonic_us,
                flags: if u.key_frame { n::FRAME_KEY } else { 0 }
                    | if u.hdr { n::FRAME_HDR } else { 0 },
                colorspace: u.colorspace,
            };
            checked(|e| unsafe { (self.0.video.submit.unwrap())(self.0.video.userdata, &f, e) })
                .map(|rc| {
                    if rc == n::NEED_IDR {
                        VideoSubmit::NeedIdr
                    } else {
                        VideoSubmit::Accepted
                    }
                })
        })
    }
    fn stop(&self) {
        let _ = self.0.with_live(|| {
            unsafe { (self.0.video.stop.unwrap())(self.0.video.userdata) };
            Ok(())
        });
    }
    fn cleanup(&self) -> MediaResult<()> {
        self.0.with_live(|| {
            checked(|e| unsafe { (self.0.video.cleanup.unwrap())(self.0.video.userdata, e) })
                .map(|_| ())
        })
    }
}
impl AudioSink for WindowsAudioSink {
    fn setup(&self, f: OpusFormat) -> MediaResult<()> {
        self.0.with_live(|| {
            let f = n::AudioFormat {
                abi_version: 1,
                struct_size: size_of::<n::AudioFormat>() as u32,
                sample_rate: f.sample_rate,
                channels: f.channels,
                streams: f.streams,
                coupled_streams: f.coupled_streams,
                samples_per_frame: f.samples_per_frame,
                channel_mask: f.channel_mask,
                mapping: f.mapping,
            };
            checked(|e| unsafe { (self.0.audio.setup.unwrap())(self.0.audio.userdata, &f, e) })
                .map(|_| ())
        })
    }
    fn start(&self) -> MediaResult<()> {
        self.0.with_live(|| {
            checked(|e| unsafe { (self.0.audio.start.unwrap())(self.0.audio.userdata, e) })
                .map(|_| ())
        })
    }
    fn submit(&self, p: OpusPacket<'_>) -> MediaResult<()> {
        self.0.with_live(|| {
            let p = n::AudioPacket {
                abi_version: 1,
                struct_size: size_of::<n::AudioPacket>() as u32,
                context: self.0.context,
                bytes: bytes(p.bytes),
                sequence: p.sequence,
                receive_monotonic_us: p.receive_monotonic_us,
            };
            checked(|e| unsafe { (self.0.audio.submit.unwrap())(self.0.audio.userdata, &p, e) })
                .map(|_| ())
        })
    }
    fn stop(&self) {
        let _ = self.0.with_live(|| {
            unsafe { (self.0.audio.stop.unwrap())(self.0.audio.userdata) };
            Ok(())
        });
    }
    fn cleanup(&self) -> MediaResult<()> {
        self.0.with_live(|| {
            checked(|e| unsafe { (self.0.audio.cleanup.unwrap())(self.0.audio.userdata, e) })
                .map(|_| ())
        })
    }
}
