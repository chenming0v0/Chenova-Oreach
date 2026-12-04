// SPDX-License-Identifier: GPL-3.0-only
#include "fixture.h"
#include "event_log.h"
#include "moonlight_bridge.h"
#include <cerrno>
#include <exception>
#include <fstream>
#include <thread>

namespace reorder {
using namespace oreach::windows;
void run_bridge(const Fixture& fixture, const std::filesystem::path& output) {
    ensure(fixture.reordered, "Bridge identity regression requires actual B-frame reordering");
    EventLog log(output / "bridge-events.jsonl");
    auto context = header<oreach_media_context_v1>();
    context.media_id = 2981; context.wire_media_id = 2981; context.generation = 1;
    Counters counters;
    MoonlightBridge bridge(Events{context, log.table()}, counters);
    AVFrame* held = nullptr;
    uint64_t presented_calls = 0, held_index = 0;
    std::exception_ptr failure;
    // 复用生产 bridge 原文件与真实 FFmpeg，保留一个未呈现输出的最后引用。
    std::thread decoder([&] {
        AVCodecContext* codec = nullptr;
        AVPacket* packet = nullptr;
        AVFrame* frame = nullptr;
        PendingFrame* pending = nullptr;
        try {
            auto h264 = avcodec_find_decoder(AV_CODEC_ID_H264);
            codec = avcodec_alloc_context3(h264); packet = av_packet_alloc(); frame = av_frame_alloc();
            ensure(codec && packet && frame, "Cannot allocate lifecycle decoder");
            codec->thread_count = 1; codec->flags |= AV_CODEC_FLAG_LOW_DELAY;
            ensure(observed_open_codec(codec, h264, nullptr) == 0, "Cannot open lifecycle decoder");
            VIDEO_FRAME_HANDLE handle; PDECODE_UNIT unit;
            while (bridge.take(&handle, &unit, true)) {
                pending = static_cast<PendingFrame*>(handle);
                av_packet_unref(packet);
                ensure(av_new_packet(packet, int(pending->bytes.size())) == 0, "Cannot allocate padded AU");
                std::memcpy(packet->data, pending->bytes.data(), pending->bytes.size());
                packet->flags = unit->frameType == FRAME_TYPE_IDR ? AV_PKT_FLAG_KEY : 0;
                ensure(observed_send_packet(codec, packet) == 0, "Lifecycle decoder rejected AU");
                bridge.complete(pending, DR_OK); pending = nullptr;
                for (;;) {
                    int result = observed_receive_frame(codec, frame);
                    if (result == AVERROR(EAGAIN)) break;
                    ensure(result == 0 && frame->opaque_ref, "Lifecycle decoder lost output identity");
                    auto tag = reinterpret_cast<FrameTag*>(frame->opaque_ref->data);
                    size_t n = size_t(tag->record.index - IndexBase);
                    ensure(n < fixture.units.size(), "Lifecycle output has unknown identity");
                    if (fixture.units[n].display % 2 == 0) {
                        bridge.presented(frame); bridge.presented(frame); presented_calls += 2;
                    } else if (!held) {
                        held = av_frame_clone(frame); held_index = tag->record.index;
                        ensure(held != nullptr, "Cannot retain output reference");
                    }
                    av_frame_unref(frame);
                }
            }
        } catch (...) {
            failure = std::current_exception();
            if (pending) bridge.complete(pending, DR_NEED_IDR);
            bridge.stop();
        }
        av_frame_free(&frame); av_packet_free(&packet); avcodec_free_context(&codec);
        if (failure) bridge.resetDecoder();
    });
    try {
        for (size_t i = 0; i < fixture.units.size(); ++i)
            ensure(bridge.submit(fixture.frame(i, context), OREACH_MEDIA_CODEC_H264) == 0, "Lifecycle submit failed");
    } catch (...) {
        bridge.stop(); decoder.join(); av_frame_free(&held); throw;
    }
    bridge.stop(); decoder.join(); bridge.resetDecoder();
    if (failure) { av_frame_free(&held); std::rethrow_exception(failure); }
    uint64_t before_release = counters.dropped, received = counters.received, presented = counters.presented;
    bool retained = held != nullptr;
    av_frame_free(&held);
    ensure(retained && received == fixture.units.size() && presented_calls == presented * 2 && presented >= 12,
           "Duplicate presentation path was not exercised");
    ensure(before_release + presented + 1 == received && counters.dropped == before_release + 1,
           "Unpresented tag was released before its last reference or counted twice");
    ensure(counters.decoded < received && counters.decoded >= received - 3,
           "Lifecycle test did not retain a reordered decoder tail at stop");
    bridge.stats(); log.validate(fixture, fixture.units.size(), false);
    std::ofstream summary(output / "bridge.json");
    summary << "{\"kind\":\"real_ffmpeg_bridge_lifecycle\",\"submitted\":" << received
            << ",\"decoded\":" << counters.decoded << ",\"presented\":" << presented
            << ",\"present_calls\":" << presented_calls << ",\"held_index\":" << held_index
            << ",\"dropped_before_last_unref\":" << before_release
            << ",\"dropped_after_last_unref\":" << counters.dropped << "}\n";
    ensure(bool(summary), "Cannot write lifecycle evidence");
}
}
