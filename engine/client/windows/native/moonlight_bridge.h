// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include <Limelight.h>
#include <windows.h>
#include <condition_variable>
#include <deque>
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
    bool presented=false;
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
    std::deque<FrameRecord> decoding_;
    bool stopped_=false, interrupt_=false;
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
    void complete(PendingFrame* frame,int result);
    void wake();
    void stop();
    void resetDecoder();
    void requestIdr();
    bool hdr() const { return hdr_; }
    void sent(AVCodecContext* context);
    void decoded(AVFrame* frame);
    void presented(AVFrame* frame);
    void released(FrameRecord* record);
    void readback(const std::wstring& path);
    std::wstring takeReadback();
    void failure(const char* detail);
    void stats();
};
int observed_send_packet(AVCodecContext* context,const AVPacket* packet);
int observed_receive_frame(AVCodecContext* context,AVFrame* frame);
}
