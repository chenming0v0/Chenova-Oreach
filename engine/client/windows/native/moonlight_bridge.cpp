// SPDX-License-Identifier: GPL-3.0-only
#include "moonlight_bridge.h"
#include <h264_stream.h>
#include <algorithm>
#include <cerrno>
#include <new>
#include <utility>
extern "C" {
#include <libavutil/error.h>
}
namespace oreach::windows {
static std::atomic<MoonlightBridge*> current{nullptr};
// 同步 ABI 提交一直持有该对象，直到解码线程报告完成。
static thread_local PendingFrame* submitting=nullptr;
PendingFrame::PendingFrame(const oreach_media_video_frame_v1& f,uint32_t codec)
    : bytes(f.bytes.data,f.bytes.data+f.bytes.len),
      record{f.frame_index,f.pts_us,f.enqueue_monotonic_us?f.enqueue_monotonic_us:clock_us(),f.colorspace} {
    unit.frameNumber=int(uint32_t(f.frame_index));
    unit.frameType=(f.flags&OREACH_MEDIA_FRAME_KEY)?FRAME_TYPE_IDR:FRAME_TYPE_PFRAME;
    unit.fullLength=int(bytes.size());
    unit.receiveTimeUs=f.receive_monotonic_us?f.receive_monotonic_us:record.queued;
    unit.enqueueTimeUs=record.queued;unit.presentationTimeUs=f.pts_us;
    unit.rtpTimestamp=uint32_t((f.pts_us/100)*9+(f.pts_us%100)*9/100);
    unit.colorspace=uint8_t(f.colorspace);unit.hdrActive=(f.flags&OREACH_MEDIA_FRAME_HDR)!=0;
    // 复用上游 NAL 边界函数恢复被 ABI 拍平的条目；不修改任何输入字节。
    size_t offset=0;
    if(codec!=OREACH_MEDIA_CODEC_AV1 && unit.frameType==FRAME_TYPE_IDR) {
        while(offset<bytes.size()) {
            int start=0,end=0;
            if(find_nal_unit(bytes.data()+offset,int(bytes.size()-offset),&start,&end)<=0)break;
            int type=codec==OREACH_MEDIA_CODEC_H264?(bytes[offset+start]&31):((bytes[offset+start]>>1)&63);
            int kind=BUFFER_TYPE_PICDATA;
            if(codec==OREACH_MEDIA_CODEC_H264) {
                if(type==7)kind=BUFFER_TYPE_SPS;else if(type==8)kind=BUFFER_TYPE_PPS;
            } else {
                if(type==32)kind=BUFFER_TYPE_VPS;else if(type==33)kind=BUFFER_TYPE_SPS;else if(type==34)kind=BUFFER_TYPE_PPS;
            }
            entries.push_back({nullptr,reinterpret_cast<char*>(bytes.data()+offset),end,kind});
            offset+=size_t(end);
        }
    }
    if(offset<bytes.size())entries.push_back({nullptr,reinterpret_cast<char*>(bytes.data()+offset),int(bytes.size()-offset),BUFFER_TYPE_PICDATA});
    for(size_t i=1;i<entries.size();++i)entries[i-1].next=&entries[i];
    unit.bufferList=entries.data();
}
MoonlightBridge::MoonlightBridge(Events events,Counters& counters,StreamObservation* observation)
    : events_(events),counters_(counters),observation_(observation?*observation:local_observation_) {
    MoonlightBridge* expected=nullptr;
    require(current.compare_exchange_strong(expected,this),-4,10,"Moonlight bridge already active");
    observation_.begin();
}
MoonlightBridge::~MoonlightBridge() { stop();current=nullptr; }
MoonlightBridge* MoonlightBridge::active() { return current.load(); }
int MoonlightBridge::submit(const oreach_media_video_frame_v1& f,uint32_t codec) {
    if (auto sink = frameSink()) sink->incoming();
    auto frame=std::make_shared<PendingFrame>(f,codec);
    std::unique_lock lock(mutex_);
    wake_.wait(lock,[&]{return stopped_ || !pending_;});
    if(stopped_)return 0;
    pending_=frame;hdr_=frame->unit.hdrActive;++counters_.received;wake_.notify_all();
    // stop 不能提前释放正在 submitDecodeUnit 中使用的输入；complete 才结束所有权。
    wake_.wait(lock,[&]{return frame->complete;});
    return frame->result==DR_NEED_IDR?OREACH_MEDIA_NEED_IDR:0;
}
bool MoonlightBridge::take(VIDEO_FRAME_HANDLE* handle,PDECODE_UNIT* unit,bool wait) {
    std::unique_lock lock(mutex_);
    if(wait) {
        waiting_for_frame_=!stopped_ && !interrupt_ && !pending_;
        wake_.notify_all();
        wake_.wait(lock,[&]{return stopped_ || interrupt_ || pending_;});
        waiting_for_frame_=false;
    }
    if(interrupt_){interrupt_=false;return false;}
    if(stopped_ || !pending_)return false;
    submitting=pending_.get();*handle=submitting;*unit=&submitting->unit;return true;
}
bool MoonlightBridge::waitForIdlePull(std::chrono::milliseconds timeout) {
    std::unique_lock lock(mutex_);
    return wake_.wait_for(lock,timeout,[&]{return waiting_for_frame_ || stopped_;}) &&
        waiting_for_frame_ && !stopped_ && !interrupt_ && !pending_;
}
void MoonlightBridge::complete(PendingFrame* frame,int result) {
    std::lock_guard lock(mutex_);
    frame->result=result;frame->complete=true;submitting=nullptr;
    if(result!=DR_OK)++counters_.dropped;
    pending_.reset();wake_.notify_all();
}
void MoonlightBridge::wake() { std::lock_guard lock(mutex_);interrupt_=true;wake_.notify_all(); }
void MoonlightBridge::stop() {
    std::lock_guard lock(mutex_);stopped_=true;observation_.stop();interrupt_=true;wake_.notify_all();
}
void MoonlightBridge::resetDecoder() {
    // 调用者已销毁并 join 上游解码器及 pacer，未消费的帧可安全完成。
    std::lock_guard lock(mutex_);
    if(pending_) {pending_->result=DR_NEED_IDR;pending_->complete=true;pending_.reset();++counters_.dropped;}
    live_=false;observation_.reset(!stopped_);interrupt_=false;wake_.notify_all();
}
void MoonlightBridge::requestIdr() { events_.emit(OREACH_MEDIA_EVENT_IDR_REQUESTED); }
void MoonlightBridge::sent(AVCodecContext* context) {
    std::lock_guard lock(mutex_);
    decoder_name_=std::string("moonlight-")+context->codec->name+(context->hw_device_ctx?"-hardware":"-software");
}
static void release_record(void* owner,uint8_t* data) {
    auto tag=reinterpret_cast<FrameTag*>(data);
    static_cast<MoonlightBridge*>(owner)->released(tag);delete tag;
}
int MoonlightBridge::send(AVCodecContext* context,const AVPacket* packet) {
    // 保留 FFmpeg 要求的包尾零填充，上游数据缓冲区已有预留空间。
    if(submitting)std::memset(const_cast<AVPacket*>(packet)->data+packet->size,0,AV_INPUT_BUFFER_PADDING_SIZE);
    if(!submitting)return avcodec_send_packet(context,packet);
    auto tag=new(std::nothrow) FrameTag(submitting->record,observation_.identity());
    if(!tag)return AVERROR(ENOMEM);
    AVBufferRef* tagged=av_buffer_create(reinterpret_cast<uint8_t*>(tag),sizeof(*tag),release_record,this,0);
    if(!tagged){delete tag;return AVERROR(ENOMEM);}
    auto mutable_packet=const_cast<AVPacket*>(packet);
    AVBufferRef* previous=mutable_packet->opaque_ref;
    mutable_packet->opaque_ref=tagged;
    int rc=avcodec_send_packet(context,packet);
    mutable_packet->opaque_ref=previous;
    if(rc==0) {
        tag->accepted.store(true,std::memory_order_release);
        live_=true;
        sent(context);
    }
    av_buffer_unref(&tagged);
    return rc;
}
void MoonlightBridge::decoded(AVFrame* frame) {
    if(!frame || !frame->opaque_ref || frame->opaque_ref->size<sizeof(FrameTag)) {
        if(live_)failure("FFmpeg frame lost packet identity");
        return;
    }
    auto tag=reinterpret_cast<FrameTag*>(frame->opaque_ref->data);
    if(!tag->accepted.load(std::memory_order_acquire)) {
        failure("FFmpeg returned an unaccepted packet identity");return;
    }
    const auto& record=tag->record;
    bool dimensions_valid;
    {
        std::lock_guard lock(mutex_);
        dimensions_valid=observation_.decoded(tag->observation,*frame,record.index,record.pts,decoder_name_);
    }
    if(!dimensions_valid)events_.failure(-12,"decoder_unavailable","decode","Invalid decoded output dimensions or crop");
    // 冻结 ABI 的时基与 steady_clock 一致，帧号/PTS 保留完整 64 位。
    auto now=clock_us();counters_.age=now>=record.queued?now-record.queued:0;
    ++counters_.decoded;events_.emit(OREACH_MEDIA_EVENT_FRAME_DECODED,record.index,record.pts);
}
void MoonlightBridge::presented(AVFrame* frame) {
    if(!frame || !frame->opaque_ref || frame->opaque_ref->size<sizeof(FrameTag))return;
    auto tag=reinterpret_cast<FrameTag*>(frame->opaque_ref->data);
    if(!tag->accepted.load(std::memory_order_acquire) || tag->presented.exchange(true,std::memory_order_acq_rel))return;
    const auto& record=tag->record;
    const auto shown = clock_us();
    if (auto sink = frameSink()) sink->presented(frame, record.index, record.pts, shown);
    ++counters_.presented;
    {std::lock_guard lock(mutex_);last_pts_=record.pts;last_presented_=shown;
        observation_.presented(tag->observation,last_presented_);}
    events_.emit(OREACH_MEDIA_EVENT_FRAME_PRESENTED,record.index,record.pts);
    if(counters_.presented==1 || counters_.presented%30==0)stats();
}
void MoonlightBridge::released(FrameTag* tag) {
    if(tag->accepted.load(std::memory_order_acquire) && !tag->presented.load(std::memory_order_acquire))++counters_.dropped;
}
void MoonlightBridge::readback(const std::wstring& path) {
    std::lock_guard lock(mutex_);require(!stopped_,-8,11,"No active Moonlight renderer");
    require(screenshot_.empty(),-4,11,"Readback already pending");screenshot_=path;
}
std::wstring MoonlightBridge::takeReadback() { std::lock_guard lock(mutex_);return std::exchange(screenshot_,{}); }
void MoonlightBridge::failure(const char* detail) { events_.failure(-25,"native_failure","present",detail); }
void MoonlightBridge::stats() {
    std::lock_guard lock(mutex_);std::ostringstream s;
    s<<"{\"frames_received\":"<<counters_.received<<",\"frames_decoded\":"<<counters_.decoded
     <<",\"frames_presented\":"<<counters_.presented<<",\"last_presented_pts_us\":"<<last_pts_
     <<",\"last_presented_monotonic_us\":"<<last_presented_<<",\"audio_packets_received\":"<<counters_.audio_packets
     <<",\"audio_frames_decoded\":"<<counters_.audio_decoded<<",\"audio_frames_played\":"<<counters_.audio_played
     <<",\"audio_frames_captured\":0,\"video_packets_dropped\":"<<counters_.dropped
     <<",\"oversize_datagrams\":0,\"video_queue_age_us\":"<<counters_.age
     <<",\"decoder_name\":"<<quote(decoder_name_)<<",\"encoder_name\":null,\"audio_source\":"
     <<(counters_.audio_played?"\"sdl_device_callback\"":"\"none\"")<<"}";
    events_.emit(OREACH_MEDIA_EVENT_STATISTICS,0,0,0,s.str());
}
int observed_open_codec(AVCodecContext* context,const AVCodec* codec,AVDictionary** options) {
    if(context)context->flags|=AV_CODEC_FLAG_COPY_OPAQUE;
    // 显示线程与补偿线程各可持有一对参考帧，为硬解码表面池预留对应的槽位。
    if (context && context->hw_device_ctx) {
        auto* bridge = MoonlightBridge::active();
        if (bridge && bridge->usesFrameHistory()) context->extra_hw_frames += 4;
    }
    return avcodec_open2(context,codec,options);
}
int observed_send_packet(AVCodecContext* context,const AVPacket* packet) {
    if(auto bridge=MoonlightBridge::active())return bridge->send(context,packet);
    return avcodec_send_packet(context,packet);
}
int observed_receive_frame(AVCodecContext* context,AVFrame* frame) {
    int rc=avcodec_receive_frame(context,frame);
    if(rc==0)if(auto bridge=MoonlightBridge::active())bridge->decoded(frame);
    return rc;
}
}
using oreach::windows::MoonlightBridge;
extern "C" {
uint64_t LiGetMicroseconds() { return oreach::windows::clock_us(); }
bool LiWaitForNextVideoFrame(VIDEO_FRAME_HANDLE* h,PDECODE_UNIT* du) { auto b=MoonlightBridge::active();return b && b->take(h,du,true); }
bool LiPollNextVideoFrame(VIDEO_FRAME_HANDLE* h,PDECODE_UNIT* du) { auto b=MoonlightBridge::active();return b && b->take(h,du,false); }
void LiCompleteVideoFrame(VIDEO_FRAME_HANDLE h,int result) { MoonlightBridge::active()->complete(static_cast<oreach::windows::PendingFrame*>(h),result); }
void LiWakeWaitForVideoFrame() { if(auto b=MoonlightBridge::active())b->wake(); }
void LiRequestIdrFrame() { if(auto b=MoonlightBridge::active())b->requestIdr(); }
bool LiGetCurrentHostDisplayHdrMode() { auto b=MoonlightBridge::active();return b && b->hdr(); }
// v1 sink 不提供网络 RTT 与带外 HDR 元数据；上游按不可用处理，保留码流自身元数据。
bool LiGetEstimatedRttInfo(uint32_t*,uint32_t*) { return false; }
bool LiGetHdrMetadata(PSS_HDR_METADATA) { return false; }
}
