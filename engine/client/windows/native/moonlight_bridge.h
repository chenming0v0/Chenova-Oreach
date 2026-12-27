// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include "stream_observation.h"
#include "gap/frame_sink.h"
#include <Limelight.h>
#include <windows.h>
#include <atomic>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <vector>
#include <utility>
extern "C" {
#include <libavcodec/avcodec.h>
}
namespace oreach::windows {
struct FrameRecord {
    uint64_t index=0, pts=0, queued=0;
    uint32_t colorspace=0;
};
struct FrameTag {
    FrameRecord record;
    std::atomic<bool> accepted{false},presented{false};
    FrameObservation observation;
    FrameTag(const FrameRecord& value,FrameObservation identity) : record(value),observation(std::move(identity)) {}
};
struct PendingFrame {
    std::vector<uint8_t> bytes;
    std::vector<LENTRY> entries;
    DECODE_UNIT unit{};
    FrameRecord record;
    bool complete=false;
    int result=DR_OK;
    PendingFrame(const oreach_media_video_frame_v1& frame,uint32_t codec);
};
class MoonlightBridge {
    Events events_; Counters& counters_;
    StreamObservation local_observation_;
    StreamObservation& observation_;
    std::mutex frame_sink_mutex_;
    std::shared_ptr<gap::FrameSink> frame_sink_;
    std::shared_ptr<gap::FrameSink> frameSink() {
        std::lock_guard lock(frame_sink_mutex_);
        return frame_sink_;
    }
    std::mutex mutex_;
    std::condition_variable wake_;
    std::shared_ptr<PendingFrame> pending_;
    std::atomic<bool> live_{false};
    bool stopped_=false, interrupt_=false, waiting_for_frame_=false;
    std::atomic<bool> hdr_{false};
    std::wstring screenshot_;
    std::string decoder_name_="moonlight-ffmpeg";
    uint64_t last_pts_=0,last_presented_=0;
public:
    MoonlightBridge(Events events,Counters& counters,StreamObservation* observation=nullptr);
    ~MoonlightBridge();
    static MoonlightBridge* active();
    void setFrameSink(std::shared_ptr<gap::FrameSink> sink) {
        std::lock_guard lock(frame_sink_mutex_);
        frame_sink_ = std::move(sink);
    }
    bool usesFrameHistory() { return bool(frameSink()); }
    int submit(const oreach_media_video_frame_v1& frame,uint32_t codec);
    bool take(VIDEO_FRAME_HANDLE* handle,PDECODE_UNIT* unit,bool wait);
    // 私有配置探测只观察空队列阻塞，不提交帧或改变正式 pull 的退出条件。
    bool waitForIdlePull(std::chrono::milliseconds timeout);
    void complete(PendingFrame* frame,int result);
    int send(AVCodecContext* context,const AVPacket* packet);
    void wake();
    void stop();
    void resetDecoder();
    void suspendObservation() { observation_.stop(); }
    void requestIdr();
    bool hdr() const { return hdr_; }
    void sent(AVCodecContext* context);
    void decoded(AVFrame* frame);
    void presented(AVFrame* frame);
    void released(FrameTag* tag);
    void readback(const std::wstring& path);
    std::wstring takeReadback();
    void failure(const char* detail);
    void stats();
};
int observed_open_codec(AVCodecContext* context,const AVCodec* codec,AVDictionary** options);
int observed_send_packet(AVCodecContext* context,const AVPacket* packet);
int observed_receive_frame(AVCodecContext* context,AVFrame* frame);
}
