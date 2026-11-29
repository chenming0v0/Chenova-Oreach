// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_abi.py 生成；平台无关的原生边界，不包装所有权。
#![allow(non_camel_case_types)]
#[cfg(not(target_pointer_width = "64"))]
compile_error!("媒体 ABI v1 只支持 64 位目标");
pub const ABI_VERSION: u32 = 1;
pub const OK: i32 = 0;
pub const NEED_IDR: i32 = 1;
pub const BUFFER_TOO_SMALL: i32 = -1;
pub const INVALID_INPUT: i32 = -2;
pub const UNSUPPORTED: i32 = -3;
pub const BUSY: i32 = -4;
pub const UNAUTHORIZED: i32 = -5;
pub const STALE_GENERATION: i32 = -6;
pub const STALE_HANDLE: i32 = -7;
pub const INVALID_STATE: i32 = -8;
pub const PERMISSION_DENIED: i32 = -9;
pub const PERMISSION_REQUIRED: i32 = -10;
pub const CAPTURE_UNAVAILABLE: i32 = -11;
pub const DECODER_UNAVAILABLE: i32 = -12;
pub const AUDIO_UNAVAILABLE: i32 = -13;
pub const PORT_IN_USE: i32 = -14;
pub const MTU_UNSUPPORTED: i32 = -15;
pub const PAIRING_FAILED: i32 = -16;
pub const PAIRING_CANCELLED: i32 = -17;
pub const PAIRING_AMBIGUOUS: i32 = -18;
pub const CERTIFICATE_CHANGED: i32 = -19;
pub const APP_NOT_FOUND: i32 = -20;
pub const TIMEOUT: i32 = -21;
pub const CANCELLED: i32 = -22;
pub const TRANSPORT_CLOSED: i32 = -23;
pub const QUEUE_FULL: i32 = -24;
pub const NATIVE_FAILURE: i32 = -25;
pub const IO: i32 = -26;
pub const INTERNAL: i32 = -27;
pub const NOT_FOUND: i32 = -28;
pub const CODEC_H264: u32 = 1;
pub const CODEC_HEVC: u32 = 2;
pub const CODEC_AV1: u32 = 3;
pub const FRAME_KEY: u32 = 1;
pub const FRAME_HDR: u32 = 2;
pub const PLATFORM_WINDOWS_HWND: u32 = 1;
pub const PLATFORM_ANDROID_SURFACE: u32 = 2;
pub const PLATFORM_ANDROID_CAPTURE: u32 = 3;
pub const EVENT_CONNECTION_STARTED: u32 = 1;
pub const EVENT_HOST_ACTIVE: u32 = 2;
pub const EVENT_PAIRING_SUBMITTED: u32 = 3;
pub const EVENT_PAIRING_VERIFIED: u32 = 4;
pub const EVENT_FRAME_DECODED: u32 = 5;
pub const EVENT_FRAME_PRESENTED: u32 = 6;
pub const EVENT_AUDIO_PLAYED: u32 = 7;
pub const EVENT_STATISTICS: u32 = 8;
pub const EVENT_ERROR: u32 = 9;
pub const EVENT_STOP_REQUESTED: u32 = 10;
pub const EVENT_IDR_REQUESTED: u32 = 11;
pub const VIDEO_CAP_REFERENCE_INVALIDATION_H264: u32 = 1;
pub const VIDEO_CAP_REFERENCE_INVALIDATION_HEVC: u32 = 2;
pub const VIDEO_CAP_REFERENCE_INVALIDATION_AV1: u32 = 4;
pub const AUDIO_CAP_ARBITRARY_DURATION: u32 = 1;
pub const STAGE_REQUEST: u32 = 1;
pub const STAGE_AUTHORIZATION: u32 = 2;
pub const STAGE_PERMISSION: u32 = 3;
pub const STAGE_HOST_PREPARE: u32 = 4;
pub const STAGE_ROUTE: u32 = 5;
pub const STAGE_PAIRING: u32 = 6;
pub const STAGE_APP_LIST: u32 = 7;
pub const STAGE_LAUNCH: u32 = 8;
pub const STAGE_NEGOTIATION: u32 = 9;
pub const STAGE_DECODE: u32 = 10;
pub const STAGE_PRESENT: u32 = 11;
pub const STAGE_AUDIO: u32 = 12;
pub const STAGE_INPUT: u32 = 13;
pub const STAGE_STOP: u32 = 14;
pub const STAGE_REGISTRY: u32 = 15;
pub type OnEvent =
    Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void, event: *const Event)>;
pub type VideoSetup = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        format: *const VideoFormat,
        error: *mut Error,
    ) -> i32,
>;
pub type VideoStart =
    Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void, error: *mut Error) -> i32>;
pub type VideoSubmit = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        packet: *const VideoFrame,
        error: *mut Error,
    ) -> i32,
>;
pub type VideoStop = Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void)>;
pub type VideoCleanup =
    Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void, error: *mut Error) -> i32>;
pub type AudioSetup = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        format: *const AudioFormat,
        error: *mut Error,
    ) -> i32,
>;
pub type AudioStart =
    Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void, error: *mut Error) -> i32>;
pub type AudioSubmit = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        packet: *const AudioPacket,
        error: *mut Error,
    ) -> i32,
>;
pub type AudioStop = Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void)>;
pub type AudioCleanup =
    Option<unsafe extern "C" fn(userdata: *mut core::ffi::c_void, error: *mut Error) -> i32>;
pub type SecretRead = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        key: *const Bytes,
        output: *mut Buffer,
        error: *mut Error,
    ) -> i32,
>;
pub type SecretWrite = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        key: *const Bytes,
        value: *const Bytes,
        error: *mut Error,
    ) -> i32,
>;
pub type SecretRemove = Option<
    unsafe extern "C" fn(
        userdata: *mut core::ffi::c_void,
        key: *const Bytes,
        error: *mut Error,
    ) -> i32,
>;

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Bytes {
    pub abi_version: u32,
    pub struct_size: u32,
    pub data: *const u8,
    pub len: u64,
}
const _: () = assert!(core::mem::size_of::<Bytes>() == 24);
const _: () = assert!(core::mem::align_of::<Bytes>() == 8);
const _: () = assert!(core::mem::offset_of!(Bytes, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Bytes, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Bytes, data) == 8);
const _: () = assert!(core::mem::offset_of!(Bytes, len) == 16);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Buffer {
    pub abi_version: u32,
    pub struct_size: u32,
    pub data: *mut u8,
    pub capacity: u64,
    pub written: u64,
}
const _: () = assert!(core::mem::size_of::<Buffer>() == 32);
const _: () = assert!(core::mem::align_of::<Buffer>() == 8);
const _: () = assert!(core::mem::offset_of!(Buffer, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Buffer, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Buffer, data) == 8);
const _: () = assert!(core::mem::offset_of!(Buffer, capacity) == 16);
const _: () = assert!(core::mem::offset_of!(Buffer, written) == 24);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Context {
    pub abi_version: u32,
    pub struct_size: u32,
    pub media_id: u64,
    pub wire_media_id: u64,
    pub generation: u64,
}
const _: () = assert!(core::mem::size_of::<Context>() == 32);
const _: () = assert!(core::mem::align_of::<Context>() == 8);
const _: () = assert!(core::mem::offset_of!(Context, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Context, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Context, media_id) == 8);
const _: () = assert!(core::mem::offset_of!(Context, wire_media_id) == 16);
const _: () = assert!(core::mem::offset_of!(Context, generation) == 24);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Error {
    pub abi_version: u32,
    pub struct_size: u32,
    pub code: i32,
    pub stage: u32,
    pub upstream_code: i32,
    pub has_upstream_code: u32,
    pub detail: Buffer,
}
const _: () = assert!(core::mem::size_of::<Error>() == 56);
const _: () = assert!(core::mem::align_of::<Error>() == 8);
const _: () = assert!(core::mem::offset_of!(Error, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Error, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Error, code) == 8);
const _: () = assert!(core::mem::offset_of!(Error, stage) == 12);
const _: () = assert!(core::mem::offset_of!(Error, upstream_code) == 16);
const _: () = assert!(core::mem::offset_of!(Error, has_upstream_code) == 20);
const _: () = assert!(core::mem::offset_of!(Error, detail) == 24);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Endpoint {
    pub abi_version: u32,
    pub struct_size: u32,
    pub address_family: u32,
    pub base_port: u32,
    pub address: [u8; 16],
    pub ports: [u16; 6],
    pub reserved: u32,
}
const _: () = assert!(core::mem::size_of::<Endpoint>() == 48);
const _: () = assert!(core::mem::align_of::<Endpoint>() == 4);
const _: () = assert!(core::mem::offset_of!(Endpoint, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Endpoint, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Endpoint, address_family) == 8);
const _: () = assert!(core::mem::offset_of!(Endpoint, base_port) == 12);
const _: () = assert!(core::mem::offset_of!(Endpoint, address) == 16);
const _: () = assert!(core::mem::offset_of!(Endpoint, ports) == 32);
const _: () = assert!(core::mem::offset_of!(Endpoint, reserved) == 44);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct VideoFormat {
    pub abi_version: u32,
    pub struct_size: u32,
    pub codec: u32,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bit_depth: u32,
    pub hdr: u32,
    pub colorspace: u32,
    pub reserved: u32,
}
const _: () = assert!(core::mem::size_of::<VideoFormat>() == 40);
const _: () = assert!(core::mem::align_of::<VideoFormat>() == 4);
const _: () = assert!(core::mem::offset_of!(VideoFormat, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(VideoFormat, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(VideoFormat, codec) == 8);
const _: () = assert!(core::mem::offset_of!(VideoFormat, width) == 12);
const _: () = assert!(core::mem::offset_of!(VideoFormat, height) == 16);
const _: () = assert!(core::mem::offset_of!(VideoFormat, fps) == 20);
const _: () = assert!(core::mem::offset_of!(VideoFormat, bit_depth) == 24);
const _: () = assert!(core::mem::offset_of!(VideoFormat, hdr) == 28);
const _: () = assert!(core::mem::offset_of!(VideoFormat, colorspace) == 32);
const _: () = assert!(core::mem::offset_of!(VideoFormat, reserved) == 36);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct VideoFrame {
    pub abi_version: u32,
    pub struct_size: u32,
    pub context: Context,
    pub bytes: Bytes,
    pub frame_index: u64,
    pub pts_us: u64,
    pub receive_monotonic_us: u64,
    pub enqueue_monotonic_us: u64,
    pub flags: u32,
    pub colorspace: u32,
}
const _: () = assert!(core::mem::size_of::<VideoFrame>() == 104);
const _: () = assert!(core::mem::align_of::<VideoFrame>() == 8);
const _: () = assert!(core::mem::offset_of!(VideoFrame, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(VideoFrame, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(VideoFrame, context) == 8);
const _: () = assert!(core::mem::offset_of!(VideoFrame, bytes) == 40);
const _: () = assert!(core::mem::offset_of!(VideoFrame, frame_index) == 64);
const _: () = assert!(core::mem::offset_of!(VideoFrame, pts_us) == 72);
const _: () = assert!(core::mem::offset_of!(VideoFrame, receive_monotonic_us) == 80);
const _: () = assert!(core::mem::offset_of!(VideoFrame, enqueue_monotonic_us) == 88);
const _: () = assert!(core::mem::offset_of!(VideoFrame, flags) == 96);
const _: () = assert!(core::mem::offset_of!(VideoFrame, colorspace) == 100);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct AudioFormat {
    pub abi_version: u32,
    pub struct_size: u32,
    pub sample_rate: u32,
    pub channels: u32,
    pub streams: u32,
    pub coupled_streams: u32,
    pub samples_per_frame: u32,
    pub channel_mask: u32,
    pub mapping: [u8; 8],
}
const _: () = assert!(core::mem::size_of::<AudioFormat>() == 40);
const _: () = assert!(core::mem::align_of::<AudioFormat>() == 4);
const _: () = assert!(core::mem::offset_of!(AudioFormat, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(AudioFormat, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(AudioFormat, sample_rate) == 8);
const _: () = assert!(core::mem::offset_of!(AudioFormat, channels) == 12);
const _: () = assert!(core::mem::offset_of!(AudioFormat, streams) == 16);
const _: () = assert!(core::mem::offset_of!(AudioFormat, coupled_streams) == 20);
const _: () = assert!(core::mem::offset_of!(AudioFormat, samples_per_frame) == 24);
const _: () = assert!(core::mem::offset_of!(AudioFormat, channel_mask) == 28);
const _: () = assert!(core::mem::offset_of!(AudioFormat, mapping) == 32);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct AudioPacket {
    pub abi_version: u32,
    pub struct_size: u32,
    pub context: Context,
    pub bytes: Bytes,
    pub sequence: u64,
    pub receive_monotonic_us: u64,
}
const _: () = assert!(core::mem::size_of::<AudioPacket>() == 80);
const _: () = assert!(core::mem::align_of::<AudioPacket>() == 8);
const _: () = assert!(core::mem::offset_of!(AudioPacket, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(AudioPacket, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(AudioPacket, context) == 8);
const _: () = assert!(core::mem::offset_of!(AudioPacket, bytes) == 40);
const _: () = assert!(core::mem::offset_of!(AudioPacket, sequence) == 64);
const _: () = assert!(core::mem::offset_of!(AudioPacket, receive_monotonic_us) == 72);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Event {
    pub abi_version: u32,
    pub struct_size: u32,
    pub context: Context,
    pub kind: u32,
    pub status: i32,
    pub frame_index: u64,
    pub pts_us: u64,
    pub monotonic_us: u64,
    pub value: u64,
    pub payload: Bytes,
}
const _: () = assert!(core::mem::size_of::<Event>() == 104);
const _: () = assert!(core::mem::align_of::<Event>() == 8);
const _: () = assert!(core::mem::offset_of!(Event, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Event, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Event, context) == 8);
const _: () = assert!(core::mem::offset_of!(Event, kind) == 40);
const _: () = assert!(core::mem::offset_of!(Event, status) == 44);
const _: () = assert!(core::mem::offset_of!(Event, frame_index) == 48);
const _: () = assert!(core::mem::offset_of!(Event, pts_us) == 56);
const _: () = assert!(core::mem::offset_of!(Event, monotonic_us) == 64);
const _: () = assert!(core::mem::offset_of!(Event, value) == 72);
const _: () = assert!(core::mem::offset_of!(Event, payload) == 80);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Events {
    pub abi_version: u32,
    pub struct_size: u32,
    pub userdata: *mut core::ffi::c_void,
    pub on_event: OnEvent,
}
const _: () = assert!(core::mem::size_of::<Events>() == 24);
const _: () = assert!(core::mem::align_of::<Events>() == 8);
const _: () = assert!(core::mem::offset_of!(Events, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(Events, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(Events, userdata) == 8);
const _: () = assert!(core::mem::offset_of!(Events, on_event) == 16);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct VideoSink {
    pub abi_version: u32,
    pub struct_size: u32,
    pub userdata: *mut core::ffi::c_void,
    pub setup: VideoSetup,
    pub start: VideoStart,
    pub submit: VideoSubmit,
    pub stop: VideoStop,
    pub cleanup: VideoCleanup,
    pub capabilities: u32,
    pub reserved: u32,
}
const _: () = assert!(core::mem::size_of::<VideoSink>() == 64);
const _: () = assert!(core::mem::align_of::<VideoSink>() == 8);
const _: () = assert!(core::mem::offset_of!(VideoSink, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(VideoSink, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(VideoSink, userdata) == 8);
const _: () = assert!(core::mem::offset_of!(VideoSink, setup) == 16);
const _: () = assert!(core::mem::offset_of!(VideoSink, start) == 24);
const _: () = assert!(core::mem::offset_of!(VideoSink, submit) == 32);
const _: () = assert!(core::mem::offset_of!(VideoSink, stop) == 40);
const _: () = assert!(core::mem::offset_of!(VideoSink, cleanup) == 48);
const _: () = assert!(core::mem::offset_of!(VideoSink, capabilities) == 56);
const _: () = assert!(core::mem::offset_of!(VideoSink, reserved) == 60);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct AudioSink {
    pub abi_version: u32,
    pub struct_size: u32,
    pub userdata: *mut core::ffi::c_void,
    pub setup: AudioSetup,
    pub start: AudioStart,
    pub submit: AudioSubmit,
    pub stop: AudioStop,
    pub cleanup: AudioCleanup,
    pub capabilities: u32,
    pub reserved: u32,
}
const _: () = assert!(core::mem::size_of::<AudioSink>() == 64);
const _: () = assert!(core::mem::align_of::<AudioSink>() == 8);
const _: () = assert!(core::mem::offset_of!(AudioSink, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(AudioSink, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(AudioSink, userdata) == 8);
const _: () = assert!(core::mem::offset_of!(AudioSink, setup) == 16);
const _: () = assert!(core::mem::offset_of!(AudioSink, start) == 24);
const _: () = assert!(core::mem::offset_of!(AudioSink, submit) == 32);
const _: () = assert!(core::mem::offset_of!(AudioSink, stop) == 40);
const _: () = assert!(core::mem::offset_of!(AudioSink, cleanup) == 48);
const _: () = assert!(core::mem::offset_of!(AudioSink, capabilities) == 56);
const _: () = assert!(core::mem::offset_of!(AudioSink, reserved) == 60);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct SecretStore {
    pub abi_version: u32,
    pub struct_size: u32,
    pub userdata: *mut core::ffi::c_void,
    pub read: SecretRead,
    pub write: SecretWrite,
    pub remove: SecretRemove,
}
const _: () = assert!(core::mem::size_of::<SecretStore>() == 40);
const _: () = assert!(core::mem::align_of::<SecretStore>() == 8);
const _: () = assert!(core::mem::offset_of!(SecretStore, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(SecretStore, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(SecretStore, userdata) == 8);
const _: () = assert!(core::mem::offset_of!(SecretStore, read) == 16);
const _: () = assert!(core::mem::offset_of!(SecretStore, write) == 24);
const _: () = assert!(core::mem::offset_of!(SecretStore, remove) == 32);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct PlatformRegistration {
    pub abi_version: u32,
    pub struct_size: u32,
    pub kind: u32,
    pub reserved: u32,
    pub native_object: *mut core::ffi::c_void,
    pub jni_env: *mut core::ffi::c_void,
    pub java_object: *mut core::ffi::c_void,
}
const _: () = assert!(core::mem::size_of::<PlatformRegistration>() == 40);
const _: () = assert!(core::mem::align_of::<PlatformRegistration>() == 8);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, kind) == 8);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, reserved) == 12);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, native_object) == 16);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, jni_env) == 24);
const _: () = assert!(core::mem::offset_of!(PlatformRegistration, java_object) == 32);

#[derive(Clone, Copy)]
#[repr(C)]
pub struct PlatformBinding {
    pub abi_version: u32,
    pub struct_size: u32,
    pub kind: u32,
    pub reserved: u32,
    pub native_object: *mut core::ffi::c_void,
    pub java_vm: *mut core::ffi::c_void,
    pub java_global_ref: *mut core::ffi::c_void,
}
const _: () = assert!(core::mem::size_of::<PlatformBinding>() == 40);
const _: () = assert!(core::mem::align_of::<PlatformBinding>() == 8);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, abi_version) == 0);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, struct_size) == 4);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, kind) == 8);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, reserved) == 12);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, native_object) == 16);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, java_vm) == 24);
const _: () = assert!(core::mem::offset_of!(PlatformBinding, java_global_ref) == 32);

extern "C" {
    pub fn oreach_media_client_create_v1(
        events: *const Events,
        secrets: *const SecretStore,
        out_handle: *mut u64,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_client_configure_v1(
        handle: u64,
        request_json: *const Bytes,
        video: *const VideoSink,
        audio: *const AudioSink,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_client_pair_v1(
        handle: u64,
        request_json: *const Bytes,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_client_launch_v1(
        handle: u64,
        request_json: *const Bytes,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_client_list_apps_v1(
        handle: u64,
        output_json: *mut Buffer,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_client_start_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_client_input_v1(
        handle: u64,
        request_json: *const Bytes,
        accepted_count: *mut u32,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_client_interrupt_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_client_request_idr_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_client_stop_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_client_destroy_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_windows_sinks_capabilities_v1(
        output_json: *mut Buffer,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_windows_sinks_create_v1(
        binding: *const PlatformBinding,
        context: *const Context,
        events: *const Events,
        out_handle: *mut u64,
        out_video: *mut VideoSink,
        out_audio: *mut AudioSink,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_windows_sinks_destroy_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_android_sinks_capabilities_v1(
        output_json: *mut Buffer,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_sinks_create_v1(
        binding: *const PlatformBinding,
        context: *const Context,
        events: *const Events,
        out_handle: *mut u64,
        out_video: *mut VideoSink,
        out_audio: *mut AudioSink,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_sinks_destroy_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_android_host_capabilities_v1(
        output_json: *mut Buffer,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_create_v1(
        events: *const Events,
        out_handle: *mut u64,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_prepare_v1(
        handle: u64,
        request_json: *const Bytes,
        capture: *const PlatformBinding,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_snapshot_v1(
        handle: u64,
        output_json: *mut Buffer,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_arm_pairing_v1(
        handle: u64,
        request_json: *const Bytes,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_submit_pairing_pin_v1(
        handle: u64,
        request_json: *const Bytes,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_cancel_pairing_v1(
        handle: u64,
        request_json: *const Bytes,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_android_host_interrupt_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_android_host_stop_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_android_host_destroy_v1(handle: u64, error: *mut Error) -> i32;
    pub fn oreach_media_register_surface_v1(
        platform_token: u64,
        registration: *const PlatformRegistration,
        out_id: *mut u64,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_unregister_surface_v1(
        platform_token: u64,
        id: u64,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_acquire_surface_v1(
        platform_token: u64,
        id: u64,
        out_pin: *mut u64,
        out_binding: *mut PlatformBinding,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_register_capture_v1(
        platform_token: u64,
        registration: *const PlatformRegistration,
        out_id: *mut u64,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_unregister_capture_v1(
        platform_token: u64,
        id: u64,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_acquire_capture_v1(
        platform_token: u64,
        id: u64,
        out_pin: *mut u64,
        out_binding: *mut PlatformBinding,
        error: *mut Error,
    ) -> i32;
    pub fn oreach_media_release_platform_pin_v1(
        platform_token: u64,
        pin: u64,
        error: *mut Error,
    ) -> i32;
}
