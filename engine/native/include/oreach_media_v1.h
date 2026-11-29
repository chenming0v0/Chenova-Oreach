// SPDX-License-Identifier: AGPL-3.0-only
/* 由 engine/media-api/tools/generate_abi.py 生成；语义见 contracts/media-v1.md。
 * v1 固定 Windows x64、Android arm64/x86_64，默认自然对齐，禁止 pack。
 * 所有指针只在本进程使用；数据在同步调用返回前借用。不可跨运行库释放内存。
 * 回调表由接收方按值复制；userdata 存活到 stop/cleanup/join 结束。
 * 所有入口返回状态码，异常/panic 不得跨 ABI。零句柄无效。 */
#ifndef OREACH_MEDIA_V1_H
#define OREACH_MEDIA_V1_H
#include <stdint.h>
#include <stddef.h>
#if UINTPTR_MAX != UINT64_MAX
#error "Oreach media ABI v1 requires 64-bit pointers"
#endif
#if defined(_WIN32)
#define OREACH_MEDIA_CALL __cdecl
/* 各 DLL 通过自己的 .def 或定义处 dllexport 导出所实现的符号。
 * 不对共享头的全部声明加 dllexport，以免要求每个 DLL 实现全部模块。 */
#define OREACH_MEDIA_API
#else
#define OREACH_MEDIA_CALL
#define OREACH_MEDIA_API __attribute__((visibility("default")))
#endif
#if defined(__cplusplus)
#define OREACH_MEDIA_ASSERT(x) static_assert((x), #x)
#define OREACH_MEDIA_ALIGNOF(t) alignof(t)
extern "C" {
#else
#define OREACH_MEDIA_ASSERT(x) _Static_assert((x), #x)
#define OREACH_MEDIA_ALIGNOF(t) _Alignof(t)
#endif
#define OREACH_MEDIA_ABI_VERSION (1)
#define OREACH_MEDIA_OK (0)
#define OREACH_MEDIA_NEED_IDR (1)
#define OREACH_MEDIA_BUFFER_TOO_SMALL (-1)
#define OREACH_MEDIA_INVALID_INPUT (-2)
#define OREACH_MEDIA_UNSUPPORTED (-3)
#define OREACH_MEDIA_BUSY (-4)
#define OREACH_MEDIA_UNAUTHORIZED (-5)
#define OREACH_MEDIA_STALE_GENERATION (-6)
#define OREACH_MEDIA_STALE_HANDLE (-7)
#define OREACH_MEDIA_INVALID_STATE (-8)
#define OREACH_MEDIA_PERMISSION_DENIED (-9)
#define OREACH_MEDIA_PERMISSION_REQUIRED (-10)
#define OREACH_MEDIA_CAPTURE_UNAVAILABLE (-11)
#define OREACH_MEDIA_DECODER_UNAVAILABLE (-12)
#define OREACH_MEDIA_AUDIO_UNAVAILABLE (-13)
#define OREACH_MEDIA_PORT_IN_USE (-14)
#define OREACH_MEDIA_MTU_UNSUPPORTED (-15)
#define OREACH_MEDIA_PAIRING_FAILED (-16)
#define OREACH_MEDIA_PAIRING_CANCELLED (-17)
#define OREACH_MEDIA_PAIRING_AMBIGUOUS (-18)
#define OREACH_MEDIA_CERTIFICATE_CHANGED (-19)
#define OREACH_MEDIA_APP_NOT_FOUND (-20)
#define OREACH_MEDIA_TIMEOUT (-21)
#define OREACH_MEDIA_CANCELLED (-22)
#define OREACH_MEDIA_TRANSPORT_CLOSED (-23)
#define OREACH_MEDIA_QUEUE_FULL (-24)
#define OREACH_MEDIA_NATIVE_FAILURE (-25)
#define OREACH_MEDIA_IO (-26)
#define OREACH_MEDIA_INTERNAL (-27)
#define OREACH_MEDIA_NOT_FOUND (-28)
#define OREACH_MEDIA_CODEC_H264 (1)
#define OREACH_MEDIA_CODEC_HEVC (2)
#define OREACH_MEDIA_CODEC_AV1 (3)
#define OREACH_MEDIA_FRAME_KEY (1)
#define OREACH_MEDIA_FRAME_HDR (2)
#define OREACH_MEDIA_PLATFORM_WINDOWS_HWND (1)
#define OREACH_MEDIA_PLATFORM_ANDROID_SURFACE (2)
#define OREACH_MEDIA_PLATFORM_ANDROID_CAPTURE (3)
#define OREACH_MEDIA_EVENT_CONNECTION_STARTED (1)
#define OREACH_MEDIA_EVENT_HOST_ACTIVE (2)
#define OREACH_MEDIA_EVENT_PAIRING_SUBMITTED (3)
#define OREACH_MEDIA_EVENT_PAIRING_VERIFIED (4)
#define OREACH_MEDIA_EVENT_FRAME_DECODED (5)
#define OREACH_MEDIA_EVENT_FRAME_PRESENTED (6)
#define OREACH_MEDIA_EVENT_AUDIO_PLAYED (7)
#define OREACH_MEDIA_EVENT_STATISTICS (8)
#define OREACH_MEDIA_EVENT_ERROR (9)
#define OREACH_MEDIA_EVENT_STOP_REQUESTED (10)
#define OREACH_MEDIA_EVENT_IDR_REQUESTED (11)
#define OREACH_MEDIA_VIDEO_CAP_REFERENCE_INVALIDATION_H264 (1)
#define OREACH_MEDIA_VIDEO_CAP_REFERENCE_INVALIDATION_HEVC (2)
#define OREACH_MEDIA_VIDEO_CAP_REFERENCE_INVALIDATION_AV1 (4)
#define OREACH_MEDIA_AUDIO_CAP_ARBITRARY_DURATION (1)
#define OREACH_MEDIA_STAGE_REQUEST (1)
#define OREACH_MEDIA_STAGE_AUTHORIZATION (2)
#define OREACH_MEDIA_STAGE_PERMISSION (3)
#define OREACH_MEDIA_STAGE_HOST_PREPARE (4)
#define OREACH_MEDIA_STAGE_ROUTE (5)
#define OREACH_MEDIA_STAGE_PAIRING (6)
#define OREACH_MEDIA_STAGE_APP_LIST (7)
#define OREACH_MEDIA_STAGE_LAUNCH (8)
#define OREACH_MEDIA_STAGE_NEGOTIATION (9)
#define OREACH_MEDIA_STAGE_DECODE (10)
#define OREACH_MEDIA_STAGE_PRESENT (11)
#define OREACH_MEDIA_STAGE_AUDIO (12)
#define OREACH_MEDIA_STAGE_INPUT (13)
#define OREACH_MEDIA_STAGE_STOP (14)
#define OREACH_MEDIA_STAGE_REGISTRY (15)

typedef struct oreach_media_bytes_v1 oreach_media_bytes_v1;
typedef struct oreach_media_buffer_v1 oreach_media_buffer_v1;
typedef struct oreach_media_context_v1 oreach_media_context_v1;
typedef struct oreach_media_error_v1 oreach_media_error_v1;
typedef struct oreach_media_endpoint_v1 oreach_media_endpoint_v1;
typedef struct oreach_media_video_format_v1 oreach_media_video_format_v1;
typedef struct oreach_media_video_frame_v1 oreach_media_video_frame_v1;
typedef struct oreach_media_audio_format_v1 oreach_media_audio_format_v1;
typedef struct oreach_media_audio_packet_v1 oreach_media_audio_packet_v1;
typedef struct oreach_media_event_v1 oreach_media_event_v1;
typedef struct oreach_media_events_v1 oreach_media_events_v1;
typedef struct oreach_media_video_sink_v1 oreach_media_video_sink_v1;
typedef struct oreach_media_audio_sink_v1 oreach_media_audio_sink_v1;
typedef struct oreach_media_secret_store_v1 oreach_media_secret_store_v1;
typedef struct oreach_media_platform_registration_v1 oreach_media_platform_registration_v1;
typedef struct oreach_media_platform_binding_v1 oreach_media_platform_binding_v1;

typedef void (OREACH_MEDIA_CALL *oreach_media_on_event_v1)(void * userdata, const oreach_media_event_v1 * event);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_video_setup_v1)(void * userdata, const oreach_media_video_format_v1 * format, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_video_start_v1)(void * userdata, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_video_submit_v1)(void * userdata, const oreach_media_video_frame_v1 * packet, oreach_media_error_v1 * error);
typedef void (OREACH_MEDIA_CALL *oreach_media_video_stop_v1)(void * userdata);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_video_cleanup_v1)(void * userdata, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_audio_setup_v1)(void * userdata, const oreach_media_audio_format_v1 * format, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_audio_start_v1)(void * userdata, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_audio_submit_v1)(void * userdata, const oreach_media_audio_packet_v1 * packet, oreach_media_error_v1 * error);
typedef void (OREACH_MEDIA_CALL *oreach_media_audio_stop_v1)(void * userdata);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_audio_cleanup_v1)(void * userdata, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_secret_read_v1)(void * userdata, const oreach_media_bytes_v1 * key, oreach_media_buffer_v1 * output, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_secret_write_v1)(void * userdata, const oreach_media_bytes_v1 * key, const oreach_media_bytes_v1 * value, oreach_media_error_v1 * error);
typedef int32_t (OREACH_MEDIA_CALL *oreach_media_secret_remove_v1)(void * userdata, const oreach_media_bytes_v1 * key, oreach_media_error_v1 * error);

struct oreach_media_bytes_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    const uint8_t * data;
    uint64_t len;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_bytes_v1) == 24);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_bytes_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_bytes_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_bytes_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_bytes_v1, data) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_bytes_v1, len) == 16);

struct oreach_media_buffer_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint8_t * data;
    uint64_t capacity;
    uint64_t written;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_buffer_v1) == 32);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_buffer_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_buffer_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_buffer_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_buffer_v1, data) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_buffer_v1, capacity) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_buffer_v1, written) == 24);

struct oreach_media_context_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint64_t media_id;
    uint64_t wire_media_id;
    uint64_t generation;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_context_v1) == 32);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_context_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_context_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_context_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_context_v1, media_id) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_context_v1, wire_media_id) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_context_v1, generation) == 24);

struct oreach_media_error_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    int32_t code;
    uint32_t stage;
    int32_t upstream_code;
    uint32_t has_upstream_code;
    oreach_media_buffer_v1 detail;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_error_v1) == 56);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_error_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, code) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, stage) == 12);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, upstream_code) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, has_upstream_code) == 20);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_error_v1, detail) == 24);

struct oreach_media_endpoint_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint32_t address_family;
    uint32_t base_port;
    uint8_t address[16];
    uint16_t ports[6];
    uint32_t reserved;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_endpoint_v1) == 48);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_endpoint_v1) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, address_family) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, base_port) == 12);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, address) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, ports) == 32);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_endpoint_v1, reserved) == 44);

struct oreach_media_video_format_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint32_t codec;
    uint32_t width;
    uint32_t height;
    uint32_t fps;
    uint32_t bit_depth;
    uint32_t hdr;
    uint32_t colorspace;
    uint32_t reserved;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_video_format_v1) == 40);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_video_format_v1) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, codec) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, width) == 12);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, height) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, fps) == 20);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, bit_depth) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, hdr) == 28);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, colorspace) == 32);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_format_v1, reserved) == 36);

struct oreach_media_video_frame_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    oreach_media_context_v1 context;
    oreach_media_bytes_v1 bytes;
    uint64_t frame_index;
    uint64_t pts_us;
    uint64_t receive_monotonic_us;
    uint64_t enqueue_monotonic_us;
    uint32_t flags;
    uint32_t colorspace;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_video_frame_v1) == 104);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_video_frame_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, context) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, bytes) == 40);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, frame_index) == 64);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, pts_us) == 72);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, receive_monotonic_us) == 80);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, enqueue_monotonic_us) == 88);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, flags) == 96);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_frame_v1, colorspace) == 100);

struct oreach_media_audio_format_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint32_t sample_rate;
    uint32_t channels;
    uint32_t streams;
    uint32_t coupled_streams;
    uint32_t samples_per_frame;
    uint32_t channel_mask;
    uint8_t mapping[8];
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_audio_format_v1) == 40);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_audio_format_v1) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, sample_rate) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, channels) == 12);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, streams) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, coupled_streams) == 20);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, samples_per_frame) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, channel_mask) == 28);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_format_v1, mapping) == 32);

struct oreach_media_audio_packet_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    oreach_media_context_v1 context;
    oreach_media_bytes_v1 bytes;
    uint64_t sequence;
    uint64_t receive_monotonic_us;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_audio_packet_v1) == 80);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_audio_packet_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_packet_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_packet_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_packet_v1, context) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_packet_v1, bytes) == 40);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_packet_v1, sequence) == 64);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_packet_v1, receive_monotonic_us) == 72);

struct oreach_media_event_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    oreach_media_context_v1 context;
    uint32_t kind;
    int32_t status;
    uint64_t frame_index;
    uint64_t pts_us;
    uint64_t monotonic_us;
    uint64_t value;
    oreach_media_bytes_v1 payload;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_event_v1) == 104);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_event_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, context) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, kind) == 40);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, status) == 44);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, frame_index) == 48);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, pts_us) == 56);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, monotonic_us) == 64);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, value) == 72);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_event_v1, payload) == 80);

struct oreach_media_events_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    void * userdata;
    oreach_media_on_event_v1 on_event;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_events_v1) == 24);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_events_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_events_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_events_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_events_v1, userdata) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_events_v1, on_event) == 16);

struct oreach_media_video_sink_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    void * userdata;
    oreach_media_video_setup_v1 setup;
    oreach_media_video_start_v1 start;
    oreach_media_video_submit_v1 submit;
    oreach_media_video_stop_v1 stop;
    oreach_media_video_cleanup_v1 cleanup;
    uint32_t capabilities;
    uint32_t reserved;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_video_sink_v1) == 64);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_video_sink_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, userdata) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, setup) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, start) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, submit) == 32);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, stop) == 40);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, cleanup) == 48);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, capabilities) == 56);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_video_sink_v1, reserved) == 60);

struct oreach_media_audio_sink_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    void * userdata;
    oreach_media_audio_setup_v1 setup;
    oreach_media_audio_start_v1 start;
    oreach_media_audio_submit_v1 submit;
    oreach_media_audio_stop_v1 stop;
    oreach_media_audio_cleanup_v1 cleanup;
    uint32_t capabilities;
    uint32_t reserved;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_audio_sink_v1) == 64);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_audio_sink_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, userdata) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, setup) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, start) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, submit) == 32);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, stop) == 40);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, cleanup) == 48);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, capabilities) == 56);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_audio_sink_v1, reserved) == 60);

struct oreach_media_secret_store_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    void * userdata;
    oreach_media_secret_read_v1 read;
    oreach_media_secret_write_v1 write;
    oreach_media_secret_remove_v1 remove;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_secret_store_v1) == 40);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_secret_store_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_secret_store_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_secret_store_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_secret_store_v1, userdata) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_secret_store_v1, read) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_secret_store_v1, write) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_secret_store_v1, remove) == 32);

struct oreach_media_platform_registration_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint32_t kind;
    uint32_t reserved;
    void * native_object;
    void * jni_env;
    void * java_object;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_platform_registration_v1) == 40);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_platform_registration_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, kind) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, reserved) == 12);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, native_object) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, jni_env) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_registration_v1, java_object) == 32);

struct oreach_media_platform_binding_v1 {
    uint32_t abi_version;
    uint32_t struct_size;
    uint32_t kind;
    uint32_t reserved;
    void * native_object;
    void * java_vm;
    void * java_global_ref;
};
OREACH_MEDIA_ASSERT(sizeof(oreach_media_platform_binding_v1) == 40);
OREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF(oreach_media_platform_binding_v1) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, abi_version) == 0);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, struct_size) == 4);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, kind) == 8);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, reserved) == 12);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, native_object) == 16);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, java_vm) == 24);
OREACH_MEDIA_ASSERT(offsetof(oreach_media_platform_binding_v1, java_global_ref) == 32);

/* 函数实现归对应协议、平台或 ffi 任务；本头不提供占位实现。 */
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_create_v1(const oreach_media_events_v1 * events, const oreach_media_secret_store_v1 * secrets, uint64_t * out_handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_configure_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, const oreach_media_video_sink_v1 * video, const oreach_media_audio_sink_v1 * audio, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_pair_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_launch_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_list_apps_v1(uint64_t handle, oreach_media_buffer_v1 * output_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_start_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_input_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, uint32_t * accepted_count, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_interrupt_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_request_idr_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_stop_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_client_destroy_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_windows_sinks_capabilities_v1(oreach_media_buffer_v1 * output_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_windows_sinks_create_v1(const oreach_media_platform_binding_v1 * binding, const oreach_media_context_v1 * context, const oreach_media_events_v1 * events, uint64_t * out_handle, oreach_media_video_sink_v1 * out_video, oreach_media_audio_sink_v1 * out_audio, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_windows_sinks_destroy_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_sinks_capabilities_v1(oreach_media_buffer_v1 * output_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_sinks_create_v1(const oreach_media_platform_binding_v1 * binding, const oreach_media_context_v1 * context, const oreach_media_events_v1 * events, uint64_t * out_handle, oreach_media_video_sink_v1 * out_video, oreach_media_audio_sink_v1 * out_audio, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_sinks_destroy_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_capabilities_v1(oreach_media_buffer_v1 * output_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_create_v1(const oreach_media_events_v1 * events, uint64_t * out_handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_prepare_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, const oreach_media_platform_binding_v1 * capture, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_snapshot_v1(uint64_t handle, oreach_media_buffer_v1 * output_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_arm_pairing_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_submit_pairing_pin_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_cancel_pairing_v1(uint64_t handle, const oreach_media_bytes_v1 * request_json, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_interrupt_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_stop_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_android_host_destroy_v1(uint64_t handle, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_register_surface_v1(uint64_t platform_token, const oreach_media_platform_registration_v1 * registration, uint64_t * out_id, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_unregister_surface_v1(uint64_t platform_token, uint64_t id, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_acquire_surface_v1(uint64_t platform_token, uint64_t id, uint64_t * out_pin, oreach_media_platform_binding_v1 * out_binding, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_register_capture_v1(uint64_t platform_token, const oreach_media_platform_registration_v1 * registration, uint64_t * out_id, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_unregister_capture_v1(uint64_t platform_token, uint64_t id, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_acquire_capture_v1(uint64_t platform_token, uint64_t id, uint64_t * out_pin, oreach_media_platform_binding_v1 * out_binding, oreach_media_error_v1 * error);
OREACH_MEDIA_API int32_t OREACH_MEDIA_CALL oreach_media_release_platform_pin_v1(uint64_t platform_token, uint64_t pin, oreach_media_error_v1 * error);

#if defined(__cplusplus)
}
#endif
#endif
