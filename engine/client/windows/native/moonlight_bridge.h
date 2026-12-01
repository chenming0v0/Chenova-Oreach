// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include <Limelight.h>
#include <windows.h>
#include <atomic>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <vector>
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
    explicit FrameTag(const FrameRecord& value) : record(value) {}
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
    MoonlightBridge(Events events,Counters& counters);
    ~MoonlightBridge();
    static MoonlightBridge* active();
    int submit(const oreach_media_video_frame_v1& frame,uint32_t codec);
    bool take(VIDEO_FRAME_HANDLE* handle,PDECODE_UNIT* unit,bool wait);
    // 私有配置探测只观察空队列阻塞，不提交帧或改变正式 pull 的退出条件。
    bool waitForIdlePull(std::chrono::milliseconds timeout);
    void complete(PendingFrame* frame,int result);
    int send(AVCodecContext* context,const AVPacket* packet);
    void wake();
    void stop();
    void resetDecoder();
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
