// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
#include "oreach_input_features.h"
namespace om {
static void failed(Client& c,int rc,int stage,const char* detail) noexcept {
    if(!rc) return;
    c.callback_error=rc; c.callback_stage=stage;
    try { emit_error(c,rc<0?rc:OREACH_MEDIA_NATIVE_FAILURE,stage,detail,rc); } catch(...) {}
    interrupt(c);
}
static int video_setup(int format,int width,int height,int fps,void* context,int) {
    auto& c=*(Client*)context; c.video_setup=true;
    auto f=OM_INIT(oreach_media_video_format_v1);
    f.codec=(format&VIDEO_FORMAT_MASK_H264)?1:(format&VIDEO_FORMAT_MASK_H265)?2:3;
    c.video_width=width; c.video_height=height;
    f.width=width; f.height=height; f.fps=fps; f.bit_depth=(format&VIDEO_FORMAT_MASK_10BIT)?10:8;
    f.hdr=c.config["options"]["hdr"].get<bool>(); f.colorspace=c.stream.colorSpace;
    int rc=c.video.setup(c.video.userdata,&f,nullptr); if(rc) failed(c,rc,10,"视频sink初始化失败"); return rc;
}
static void video_start() { auto c=active.load(); if(c) failed(*c,c->video.start(c->video.userdata,nullptr),10,"视频sink启动失败"); }
static void video_stop() { auto c=active.load(); if(c && c->video_setup) c->video.stop(c->video.userdata); }
static void video_cleanup() {
    auto c=active.load(); if(!c || !c->video_setup || c->video_clean) return;
    int rc=c->video.cleanup(c->video.userdata,nullptr); if(!rc) c->video_clean=true; else failed(*c,rc,14,"视频sink回收失败");
}
static int audio_setup(int configuration,const POPUS_MULTISTREAM_CONFIGURATION opus,void* context,int) {
    auto& c=*(Client*)context; c.audio_setup=true;
    auto f=OM_INIT(oreach_media_audio_format_v1);
    f.sample_rate=opus->sampleRate; f.channels=opus->channelCount; f.streams=opus->streams;
    f.coupled_streams=opus->coupledStreams; f.samples_per_frame=opus->samplesPerFrame;
    f.channel_mask=CHANNEL_MASK_FROM_AUDIO_CONFIGURATION(configuration); memcpy(f.mapping,opus->mapping,8);
    int rc=c.audio.setup(c.audio.userdata,&f,nullptr); if(rc) failed(c,rc,12,"音频sink初始化失败"); return rc;
}
static void audio_start() { auto c=active.load(); if(c) failed(*c,c->audio.start(c->audio.userdata,nullptr),12,"音频sink启动失败"); }
static void audio_stop() { auto c=active.load(); if(c && c->audio_setup) c->audio.stop(c->audio.userdata); }
static void audio_cleanup() {
    auto c=active.load(); if(!c || !c->audio_setup || c->audio_clean) return;
    int rc=c->audio.cleanup(c->audio.userdata,nullptr); if(!rc) c->audio_clean=true; else failed(*c,rc,14,"音频sink回收失败");
}
static void statistics(Client& c,uint64_t age) {
    Json s={{"frames_received",c.frames.load()},{"frames_decoded",0},{"frames_presented",0},
        {"last_presented_pts_us",nullptr},{"last_presented_monotonic_us",nullptr},{"audio_packets_received",c.audio_packets.load()},
        {"audio_frames_decoded",0},{"audio_frames_played",0},{"audio_frames_captured",0},{"video_packets_dropped",0},
        {"oversize_datagrams",0},{"video_queue_age_us",age},{"decoder_name",nullptr},{"encoder_name",nullptr},{"audio_source",nullptr}};
    uint32_t rtt=0, variance=0;
    const bool has_rtt=LiGetEstimatedRttInfo(&rtt,&variance);
    const auto loss=c.video_packets.loss_percent();
    s["reception"]={{"stream_instance",c.id},{"width",c.video_width},{"height",c.video_height},
        {"video_bytes",c.video_bytes.load()},{"sample_monotonic_us",now_us()},
        {"round_trip_ms",has_rtt?Json(rtt):Json(nullptr)},{"packet_loss_percent",loss?Json(*loss):Json(nullptr)}};
    const auto receive=c.video_receive.snapshot(now_us());
    s["reception"]["video_receive"]={
        {"window_start_us",receive.window_start_us},{"window_end_us",receive.window_end_us},
        {"expected_packets",receive.expected_packets},{"received_packets",receive.received_packets},
        {"missing_packets",receive.missing_packets},{"received_bytes",receive.received_bytes},
        {"recovered_bytes",receive.recovered_bytes},{"out_of_order_packets",receive.out_of_order_packets},
        {"late_packets",receive.late_packets},{"recovered_blocks",receive.recovered_blocks},
        {"completed_blocks",receive.completed_blocks},{"failed_blocks",receive.failed_blocks},
        {"timed_out_frames",receive.timed_out_frames},{"current_gap",receive.current_gap},
        {"longest_gap",receive.longest_gap}};
    // Android 触摸模拟主机声明本地光标；旧无障碍主机保留兼容判断。
    s["reception"]["local_cursor"] = c.input_caps.at("absolute_mouse").get<bool>() &&
        ((LiGetHostFeatureFlags() & (OREACH_LOCAL_CURSOR_FEATURE | OREACH_TOUCH_CURSOR_FEATURE)) || c.input_caps.at("requires_accessibility").get<bool>());
    emit(c,OREACH_MEDIA_EVENT_STATISTICS,&s);
}
void poll_video(Client& c) {
    const uint64_t now=now_us();
    poll_video_feedback(c,now);
    if (!c.last_statistics_us || now-c.last_statistics_us>=1'000'000) {
        c.last_statistics_us=now;
        statistics(c,c.video_queue_age_us.load());
    }
    if (c.video_recovery.request(now,c.first_video_packet_us.load(),c.last_video_packet_us.load(),c.last_video_frame_us.load())) {
        // 由现有输入工作线程请求，首帧和播放后的停帧共用，最多每两秒一次。
        LiRequestIdrFrame();
        fprintf(stderr,"oreach-moonlight video_recovery reason=incomplete_frames frames=%llu\n",static_cast<unsigned long long>(c.frames.load()));
    }
}
static int video_submit(PDECODE_UNIT du) noexcept {
    auto c=active.load(); if(!c || c->cancelled) return DR_NEED_IDR;
    try {
        require(du && du->fullLength>0 && du->fullLength<=32*1024*1024,-25,10,"上游访问单元长度无效");
        std::vector<uint8_t> au; au.reserve(du->fullLength);
        for(PLENTRY p=du->bufferList;p;p=p->next) {
            require(p->data && p->length>0 && (size_t)p->length<=size_t(du->fullLength)-au.size(),-25,10,"上游访问单元链无效");
            au.insert(au.end(),(uint8_t*)p->data,(uint8_t*)p->data+p->length);
        }
        require(au.size()==(size_t)du->fullLength,-25,10,"上游访问单元不完整");
        uint32_t frame=(uint32_t)du->frameNumber;
        if(frame<c->last_frame && c->last_frame-frame>0x80000000U) c->frame_epoch+=1ULL<<32;
        c->last_frame=frame;
        auto f=OM_INIT(oreach_media_video_frame_v1); f.context=c->context; f.bytes=bytes(au.data(),au.size());
        f.frame_index=c->frame_epoch+frame; f.pts_us=du->presentationTimeUs;
        // 将上游单调时钟平移到桥的steady_clock，保持收包/入队/音频统一时基。
        uint64_t local_now=now_us(), upstream_now=LiGetMicroseconds();
        f.receive_monotonic_us=local_now-(upstream_now>=du->receiveTimeUs?std::min(local_now,upstream_now-du->receiveTimeUs):0);
        f.enqueue_monotonic_us=local_now-(upstream_now>=du->enqueueTimeUs?std::min(local_now,upstream_now-du->enqueueTimeUs):0);
        f.flags=(du->frameType==FRAME_TYPE_IDR?OREACH_MEDIA_FRAME_KEY:0)|(du->hdrActive?OREACH_MEDIA_FRAME_HDR:0); f.colorspace=du->colorspace;
        ++c->frames;
        c->video_bytes.fetch_add(au.size());
        c->last_video_frame_us=local_now;
        c->video_queue_age_us=du->enqueueTimeUs>=du->receiveTimeUs?du->enqueueTimeUs-du->receiveTimeUs:0;
        int rc=c->video.submit(c->video.userdata,&f,nullptr);
        if(rc==OREACH_MEDIA_NEED_IDR) return DR_NEED_IDR;
        if(rc) { failed(*c,rc,10,"视频sink提交失败"); return DR_NEED_IDR; }
        return DR_OK;
    } catch(...) { failed(*c,-25,10,"完整视频访问单元处理失败"); return DR_NEED_IDR; }
}
static void audio_submit(char* data,int size) noexcept {
    auto c=active.load(); if(!c || c->cancelled) return;
    // common-c 用空回调标记丢包；v1 sink只消费实际Opus包，丢包由播放端欠载补偿。
    if(!data && size==0) return;
    if(size<=0 || !data) { failed(*c,-25,12,"Opus包无效"); return; }
    auto p=OM_INIT(oreach_media_audio_packet_v1); p.context=c->context;
    p.bytes=bytes(data,size); p.sequence=++c->audio_packets; p.receive_monotonic_us=now_us();
    if(c->config["options"]["audio"]=="muted") return;
    failed(*c,c->audio.submit(c->audio.userdata,&p,nullptr),12,"Opus包提交失败");
}
static void stage_start(int stage) {
    // 只记录固定上游阶段名，不输出 RTSP/HTTP 消息或密钥。
    fprintf(stderr,"oreach-moonlight stage=%d name=%s\n",stage,LiGetStageName(stage));
    if(oreach_moonlight_cancelled()) LiInterruptConnection();
}
static void stage_complete(int stage) { if(oreach_moonlight_cancelled()) LiInterruptConnection(); (void)stage; }
static void stage_failed(int stage,int rc) noexcept {
    auto c=active.load(); if(!c) return;
    try { std::string text="Moonlight阶段失败: "; text+=LiGetStageName(stage); emit_error(*c,oreach_moonlight_cancelled()?-22:-25,9,text.c_str(),rc); } catch(...) {}
}
static void connection_started() noexcept {
    auto c=active.load(); if(!c || c->cancelled || c->callback_error) return;
    try { emit(*c,OREACH_MEDIA_EVENT_CONNECTION_STARTED); } catch(...) { failed(*c,-27,9,"连接事件投递失败"); }
}
static void connection_terminated(int code) noexcept {
    auto c=active.load(); if(!c) return; c->connected=false;
    try { if(code) emit_error(*c,-23,9,"Moonlight连接终结",code); Json reason="peer_closed"; emit(*c,OREACH_MEDIA_EVENT_STOP_REQUESTED,&reason); } catch(...) {}
    interrupt(*c);
}
static void quiet_log(const char*,...) {}
void init_callbacks(Client& c,CONNECTION_LISTENER_CALLBACKS& cl,DECODER_RENDERER_CALLBACKS& dr,AUDIO_RENDERER_CALLBACKS& ar) {
    // LiStartConnection has not spawned receive/decode threads yet. New attempts must not
    // inherit a short window, recovery cooldown, or a frame-number epoch from a failed start.
    c.video_receive.reset();
    c.video_recovery=VideoRecovery{};
    c.first_video_packet_us=0; c.last_video_packet_us=0; c.last_video_frame_us=0;
    c.video_queue_age_us=0; c.last_statistics_us=0;
    c.last_frame=0; c.frame_epoch=0;
    LiInitializeConnectionCallbacks(&cl); LiInitializeVideoCallbacks(&dr); LiInitializeAudioCallbacks(&ar);
    cl.stageStarting=stage_start; cl.stageComplete=stage_complete; cl.stageFailed=stage_failed;
    cl.connectionStarted=connection_started; cl.connectionTerminated=connection_terminated; cl.logMessage=quiet_log;
    dr.setup=video_setup; dr.start=video_start; dr.stop=video_stop; dr.cleanup=video_cleanup; dr.submitDecodeUnit=video_submit;
    dr.capabilities=((c.video.capabilities&1)?CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC:0)|((c.video.capabilities&2)?CAPABILITY_REFERENCE_FRAME_INVALIDATION_HEVC:0)|((c.video.capabilities&4)?CAPABILITY_REFERENCE_FRAME_INVALIDATION_AV1:0);
    ar.init=audio_setup; ar.start=audio_start; ar.stop=audio_stop; ar.cleanup=audio_cleanup; ar.decodeAndPlaySample=audio_submit;
    ar.capabilities=(c.audio.capabilities&1)?CAPABILITY_SUPPORTS_ARBITRARY_AUDIO_DURATION:0;
}
void cleanup_sinks(Client& c) {
    if(c.video_setup && !c.video_clean) { c.video.stop(c.video.userdata); int rc=c.video.cleanup(c.video.userdata,nullptr); require(rc==0,rc<0?rc:-25,14,"视频sink未完成回收"); c.video_clean=true; }
    if(c.audio_setup && !c.audio_clean) { c.audio.stop(c.audio.userdata); int rc=c.audio.cleanup(c.audio.userdata,nullptr); require(rc==0,rc<0?rc:-25,14,"音频sink未完成回收"); c.audio_clean=true; }
}
}

// common-c 解密成功后的收包线程调用；句柄由 stop/join 生命周期保护。
extern "C" void oreach_moonlight_video_packet(unsigned short sequence, unsigned int payload_bytes) {
    auto c=om::active.load();
    if(c && !c->cancelled) {
        const auto now=om::now_us();
        uint64_t unset=0;
        c->first_video_packet_us.compare_exchange_strong(unset,now);
        c->last_video_packet_us=now;
        c->video_packets.receive(sequence);
        c->video_receive.receive(sequence,payload_bytes,now);
    }
}

// These callbacks run on the same common-c receive thread as the packet hook.
// "completed" is a block assembled before the upstream queue advances, not a displayed frame.
extern "C" void oreach_moonlight_video_block(int completed, int recovered, unsigned int failed) {
    auto c=om::active.load(); if(!c || c->cancelled) return;
    const auto now=om::now_us();
    if(completed) c->video_receive.record_completed(now);
    // Reconstructed bytes include padding; do not label them as actual received wire bytes.
    if(recovered) c->video_receive.record_recovered(0,now);
    if(failed) c->video_receive.record_timeout(now,failed);
}
extern "C" void oreach_moonlight_video_frame_timeout(unsigned int count) {
    auto c=om::active.load(); if(!c || c->cancelled || !count) return;
    c->video_receive.record_frame_timeout(om::now_us(),count);
}
