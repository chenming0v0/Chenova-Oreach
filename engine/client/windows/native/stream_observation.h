// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include <mutex>
#include <optional>
extern "C" {
#include <libavutil/frame.h>
}

namespace oreach::windows {
struct DecodedOutput {
    uint64_t frame_index=0, pts_us=0;
    int coded_width=0, coded_height=0, visible_width=0, visible_height=0;
    std::string implementation;
};
struct PresentedOutput {
    uint64_t frame_index=0, pts_us=0, monotonic_us=0;
};
struct StreamObservationSnapshot {
    uint64_t decoder_serial=1;
    std::optional<DecodedOutput> decoder;
    std::optional<PresentedOutput> first_presented;
    bool invalid_dimensions=false;
};
struct FrameObservation {
    uint64_t sink_instance=0, decoder_serial=0;
    std::optional<DecodedOutput> decoded;
};

// 私有状态随 sink 存活；同一个 owner 重建 bridge 时仍保持递增的 decoder serial。
class StreamObservation {
    inline static std::atomic<uint64_t> next_instance_{1};
    const uint64_t instance_=next_instance_.fetch_add(1);
    mutable std::mutex mutex_;
    StreamObservationSnapshot value_;
    bool started_=false, active_=false;
    void clear() {
        value_.decoder.reset();value_.first_presented.reset();value_.invalid_dimensions=false;
    }
    bool accepts(const FrameObservation& frame) const {
        return active_ && !value_.invalid_dimensions && frame.sink_instance==instance_ &&
            frame.decoder_serial==value_.decoder_serial;
    }
public:
    void begin() {
        std::lock_guard lock(mutex_);
        if(started_)++value_.decoder_serial;
        started_=true;active_=true;clear();
    }
    void reset(bool active) {
        std::lock_guard lock(mutex_);
        ++value_.decoder_serial;active_=active;clear();
    }
    void stop() {
        std::lock_guard lock(mutex_);active_=false;clear();
    }
    FrameObservation identity() const {
        std::lock_guard lock(mutex_);return {instance_,value_.decoder_serial,{}};
    }
    // 只能在成功 receive 且生产 opaque/accepted 校验后调用；不读取 setup 或窗口尺寸。
    bool decoded(FrameObservation& tag,const AVFrame& frame,uint64_t index,uint64_t pts,
                 const std::string& implementation) {
        std::lock_guard lock(mutex_);
        if(!accepts(tag))return true;
        // AVFrame 的 crop 是 size_t，逐边界相减同时拒绝负值转换和加法溢出。
        if(frame.width<=0 || frame.height<=0 ||
           frame.crop_left>=size_t(frame.width) || frame.crop_right>=size_t(frame.width)-frame.crop_left ||
           frame.crop_top>=size_t(frame.height) || frame.crop_bottom>=size_t(frame.height)-frame.crop_top) {
            clear();value_.invalid_dimensions=true;return false;
        }
        tag.decoded=DecodedOutput{index,pts,frame.width,frame.height,
            int(size_t(frame.width)-frame.crop_left-frame.crop_right),
            int(size_t(frame.height)-frame.crop_top-frame.crop_bottom),implementation};
        if(!value_.first_presented)value_.decoder=tag.decoded;
        return true;
    }
    void presented(const FrameObservation& tag,uint64_t now) {
        std::lock_guard lock(mutex_);
        if(!accepts(tag) || !tag.decoded || value_.first_presented)return;
        // Pacer 可以丢帧或延迟；首个成功呈现必须取该 tag 的解码证据，不能拼接最新帧。
        value_.decoder=tag.decoded;
        value_.first_presented=PresentedOutput{tag.decoded->frame_index,tag.decoded->pts_us,now};
    }
    StreamObservationSnapshot snapshot() const {
        std::lock_guard lock(mutex_);return value_;
    }
};

// 调用者先在锁内复制快照，再序列化；两段 buffer 查询不消费或刷新任何观察。
inline std::string observation_json(uint64_t owner,const oreach_media_context_v1& context,
                                    const StreamObservationSnapshot& value) {
    require(!value.invalid_dimensions,-12,10,"Invalid decoded output dimensions or crop");
    std::ostringstream s;
    s<<"{\"schema_version\":2,\"owner\":"<<owner
     <<",\"native_context\":{\"media_id\":"<<context.media_id
     <<",\"wire_media_id\":"<<context.wire_media_id<<",\"generation\":"<<context.generation
     <<"},\"decoder_serial\":"<<value.decoder_serial<<",\"decoder\":";
    if(value.decoder) {
        const auto& d=*value.decoder;
        s<<"{\"source\":\"avcodec_receive_frame\",\"frame_index\":"<<d.frame_index
         <<",\"pts_us\":"<<d.pts_us<<",\"coded_width\":"<<d.coded_width
         <<",\"coded_height\":"<<d.coded_height<<",\"visible_width\":"<<d.visible_width
         <<",\"visible_height\":"<<d.visible_height<<",\"implementation\":"<<quote(d.implementation)<<"}";
    } else s<<"null";
    s<<",\"first_presented\":";
    if(value.first_presented) {
        const auto& p=*value.first_presented;
        s<<"{\"frame_index\":"<<p.frame_index<<",\"pts_us\":"<<p.pts_us
         <<",\"monotonic_us\":"<<p.monotonic_us<<"}";
    } else s<<"null";
    s<<"}";return s.str();
}
}
