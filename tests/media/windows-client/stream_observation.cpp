// SPDX-License-Identifier: GPL-3.0-only
#include "reorder/fixture.h"
#include "reorder/event_log.h"
#include "stream_observation.h"
#include "windows_control.h"
#include "test_window.h"
#include <SDL.h>
#include <fstream>
#include <thread>
#include <cwchar>
#include <cstdlib>

namespace reorder {
using namespace oreach::windows;
namespace {
void success(int result) { ensure(result==0,"Observation sink ABI operation failed"); }
uint64_t number(const std::string& json,const char* field) {
    auto key=std::string("\"")+field+"\":";
    auto start=json.find(key);
    ensure(start!=std::string::npos,"Missing observation number");
    return std::stoull(json.substr(start+key.size()));
}
bool empty(const std::string& json) {
    return json.find("\"decoder\":null")!=std::string::npos &&
        json.find("\"first_presented\":null")!=std::string::npos;
}
std::string read(uint64_t owner) {
    auto buffer=header<oreach_media_buffer_v1>();
    ensure(oreach_windows_sinks_observation_v2(owner,&buffer,nullptr)==OREACH_MEDIA_BUFFER_TOO_SMALL &&
           buffer.written>0,"Observation size query failed");
    // 活动流可以在两次读取间产生新帧；只按实际返回的 required size 扩容。
    for(int attempt=0;attempt<4;++attempt) {
        std::string value(size_t(buffer.written),'\0');
        buffer.data=reinterpret_cast<uint8_t*>(value.data());buffer.capacity=value.size();
        int result=oreach_windows_sinks_observation_v2(owner,&buffer,nullptr);
        if(result==OREACH_MEDIA_BUFFER_TOO_SMALL)continue;
        success(result);value.resize(size_t(buffer.written));return value;
    }
    throw std::runtime_error("Observation buffer did not settle");
}
void stable_read(uint64_t owner) {
    auto before=read(owner);
    uint8_t sentinel=0x5a;
    auto small=header<oreach_media_buffer_v1>();small.data=&sentinel;small.capacity=1;
    ensure(oreach_windows_sinks_observation_v2(owner,&small,nullptr)==OREACH_MEDIA_BUFFER_TOO_SMALL &&
           sentinel==0x5a && small.written==before.size(),"Small buffer changed output or required size");
    ensure(oreach_windows_sinks_observation_v2(owner,nullptr,nullptr)==OREACH_MEDIA_INVALID_INPUT,
           "Null observation buffer was accepted");
    ensure(read(owner)==before,"Read-only getter changed stable evidence");
}
struct Sink {
    uint64_t owner=0;
    oreach_media_video_sink_v1 video=header<oreach_media_video_sink_v1>();
    oreach_media_audio_sink_v1 audio=header<oreach_media_audio_sink_v1>();
    void close() {
        video.stop(video.userdata);audio.stop(audio.userdata);
        success(video.cleanup(video.userdata,nullptr));success(audio.cleanup(audio.userdata,nullptr));
    }
    ~Sink() {
        if(owner) {
            video.stop(video.userdata);audio.stop(audio.userdata);
            video.cleanup(video.userdata,nullptr);audio.cleanup(audio.userdata,nullptr);
            oreach_media_windows_sinks_destroy_v1(owner,nullptr);
        }
    }
};

// 这是私有状态接缝验证；下面 run_stream_observation 另走真实生产 DLL 解码和呈现。
void state_seams() {
    StreamObservation state;state.begin();
    auto first=state.identity(),later=state.identity();
    AVFrame frame{};frame.width=1296;frame.height=736;
    frame.crop_left=4;frame.crop_right=12;frame.crop_top=8;frame.crop_bottom=8;
    state.presented(first,1);ensure(!state.snapshot().first_presented,"Unreceived tag became evidence");
    ensure(state.decoded(first,frame,UINT64_MAX-2,UINT64_MAX-3,"moonlight-h264-software"),"Valid crop rejected");
    ensure(state.decoded(later,frame,10,20,"moonlight-h264-software"),"Later frame rejected");
    state.presented(first,9090000);
    auto proof=state.snapshot();
    ensure(proof.decoder && proof.first_presented && proof.decoder->frame_index==UINT64_MAX-2 &&
           proof.first_presented->pts_us==UINT64_MAX-3 && proof.decoder->visible_width==1280 &&
           proof.decoder->visible_height==720 && proof.decoder->coded_width==1296,"Crop or 64-bit pair mismatch");
    state.reset(true);state.presented(later,9090001);
    state.decoded(later,frame,10,20,"moonlight-h264-software");
    ensure(!state.snapshot().decoder && state.snapshot().decoder_serial>proof.decoder_serial,"Old serial survived recovery");
    StreamObservation other;other.begin();auto foreign=other.identity();
    state.decoded(foreign,frame,30,40,"moonlight-h264-software");
    ensure(!state.snapshot().decoder,"Foreign sink tag was accepted");
    auto invalid=state.identity();frame.crop_right=size_t(-1);
    ensure(!state.decoded(invalid,frame,30,40,"moonlight-h264-software") && state.snapshot().invalid_dimensions,
           "Overflowing crop was accepted");
    state.reset(true);frame.crop_right=12;auto current=state.identity();
    state.decoded(current,frame,30,40,"moonlight-h264-software");state.stop();state.presented(current,9090002);
    ensure(!state.snapshot().decoder && !state.snapshot().first_presented,"Stop retained evidence");
    state.begin();state.decoded(current,frame,30,40,"moonlight-h264-software");
    ensure(!state.snapshot().decoder,"Same sink setup reused an old serial");
}
void check_proof(const std::string& json,const oreach_media_context_v1& context,uint64_t owner,
                 const EventLog& events,uint64_t index_base,uint64_t pts_base) {
    ensure(number(json,"schema_version")==2 && number(json,"owner")==owner &&
           number(json,"media_id")==context.media_id && number(json,"wire_media_id")==context.wire_media_id &&
           number(json,"generation")==context.generation,"Observation owner/context mismatch");
    auto offset=json.find("\"decoder\":{");auto present_offset=json.find("\"first_presented\":{");
    ensure(offset!=std::string::npos && present_offset!=std::string::npos,"Missing real decoder/present evidence");
    auto decoded=json.substr(offset,present_offset-offset),presented=json.substr(present_offset);
    auto index=number(decoded,"frame_index"),pts=number(decoded,"pts_us"),at=number(presented,"monotonic_us");
    ensure(index>=index_base && index<index_base+12 && pts==pts_base+(index-index_base)*1000000/Fps &&
           number(presented,"frame_index")==index && number(presented,"pts_us")==pts && at>0,
           "Present and decoded output are not the same full-width frame");
    ensure(number(decoded,"coded_width")==Width && number(decoded,"coded_height")==Height &&
           number(decoded,"visible_width")==Width && number(decoded,"visible_height")==Height &&
           decoded.find("\"source\":\"avcodec_receive_frame\"")!=std::string::npos &&
           decoded.find("\"implementation\":\"moonlight-h264-software\"")!=std::string::npos,
           "Observation used setup/window geometry or wrong decoder source");
    bool received=false,shown=false;
    for(const auto& event:events.snapshot()) {
        ensure(event.kind!=OREACH_MEDIA_EVENT_ERROR,"Real decoder/renderer reported failure");
        if(event.index!=index || event.pts!=pts)continue;
        if(event.kind==OREACH_MEDIA_EVENT_FRAME_DECODED)received=true;
        if(event.kind==OREACH_MEDIA_EVENT_FRAME_PRESENTED && event.monotonic_us>=at)shown=true;
    }
    ensure(received && shown,"Getter proof is missing matching real C callbacks");
}
}

// 由既有 reorder/cloud_main 在相同云端 guard/watchdog 中调用；复用低延迟夹具和生产 DLL。
void run_stream_observation(const Fixture& fixture,const std::filesystem::path& output) {
    const wchar_t* github=_wgetenv(L"GITHUB_ACTIONS");const wchar_t* computer=_wgetenv(L"COMPUTERNAME");
    ensure(github && std::wcscmp(github,L"true")==0 && computer && _wcsicmp(computer,L"hei1491")!=0,
           "Only a real GitHub Windows runner may run observation media");
    ensure(!fixture.reordered && fixture.units.size()>=12,"Observation requires existing low-delay fixture");
    state_seams();
    EventLog events(output/"observation-events.jsonl");TestWindow window;Sink sink;
    auto context=header<oreach_media_context_v1>();
    context.media_id=(1ULL<<40)+407;context.wire_media_id=(1ULL<<41)+77;context.generation=(1ULL<<42)+1;
    auto binding=header<oreach_media_platform_binding_v1>();
    binding.kind=OREACH_MEDIA_PLATFORM_WINDOWS_HWND;binding.native_object=window.get();auto table=events.table();
    success(oreach_media_windows_sinks_create_v1(&binding,&context,&table,&sink.owner,&sink.video,&sink.audio,nullptr));
    std::ofstream evidence(output/"observation.jsonl");ensure(bool(evidence),"Cannot open observation evidence");
    auto record=[&](const char* phase) {
        auto value=read(sink.owner);evidence<<"{\"phase\":"<<quote(phase)<<",\"observation\":"<<value<<"}\n"<<std::flush;
        ensure(bool(evidence),"Cannot write observation evidence");return value;
    };
    ensure(empty(record("created")),"Owner creation fabricated decoder evidence");stable_read(sink.owner);
    success(oreach_windows_sinks_options_v1(sink.owner,0,1,0,nullptr,nullptr,nullptr));
    auto format=header<oreach_media_video_format_v1>();format.codec=OREACH_MEDIA_CODEC_H264;
    // 请求与真实码流故意不同，证明 getter 使用实际输出；原 renderer/reorder 门槛保持不变。
    format.width=Width+32;format.height=Height+16;format.fps=Fps;format.bit_depth=8;format.colorspace=1;
    success(sink.video.setup(sink.video.userdata,&format,nullptr));
    ensure(empty(record("initialized_sample")),"Initialization sample became production evidence");stable_read(sink.owner);
    success(sink.video.start(sink.video.userdata,nullptr));
    uint64_t previous_serial=0;
    for(unsigned round=0;round<3;++round) {
        auto current=record("before_input");auto serial=number(current,"decoder_serial");
        ensure(empty(current) && serial>previous_serial,"New decoder retained proof or reused its serial");
        uint64_t index_base=(1ULL<<48)+round*100,pts_base=(1ULL<<57)+round*10000000;
        auto start=clock_us();
        for(size_t i=0;i<12;++i) {
            while(clock_us()<start+i*1000000/Fps)std::this_thread::sleep_for(std::chrono::milliseconds(1));
            auto frame=fixture.frame(i,context);frame.frame_index=index_base+i;frame.pts_us=pts_base+i*1000000/Fps;
            success(sink.video.submit(sink.video.userdata,&frame,nullptr));
        }
        std::string proof;auto until=clock_us()+3000000;
        do {
            proof=read(sink.owner);
            if(proof.find("\"first_presented\":{")!=std::string::npos)break;
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        } while(clock_us()<until);
        check_proof(proof,context,sink.owner,events,index_base,pts_base);
        record("presented");stable_read(sink.owner);previous_serial=number(proof,"decoder_serial");
        if(round==0) {
            SDL_Event reset{};reset.type=SDL_RENDER_DEVICE_RESET;
            ensure(SDL_PushEvent(&reset)==1,"Cannot request actual renderer recovery");
            until=clock_us()+10000000;
            do {
                current=read(sink.owner);
                if(number(current,"decoder_serial")>previous_serial)break;
                std::this_thread::sleep_for(std::chrono::milliseconds(5));
            } while(clock_us()<until);
            ensure(empty(record("recovered")) && number(current,"decoder_serial")>previous_serial,
                   "Recovery did not clear proof and advance serial");
        } else if(round==1) {
            sink.close();ensure(empty(record("cleaned")),"Cleanup retained decoder evidence");
            success(sink.video.setup(sink.video.userdata,&format,nullptr));
            ensure(empty(record("setup_again")),"Repeated setup published its sample");
            success(sink.video.start(sink.video.userdata,nullptr));
        }
    }
    sink.video.stop(sink.video.userdata);ensure(empty(record("stopped")),"Stop retained first-presented proof");
    sink.close();ensure(empty(record("final_cleaned")),"Final cleanup retained decoder evidence");
    auto destroyed=sink.owner;success(oreach_media_windows_sinks_destroy_v1(destroyed,nullptr));sink.owner=0;
    auto buffer=header<oreach_media_buffer_v1>();
    ensure(oreach_windows_sinks_observation_v2(destroyed,&buffer,nullptr)==OREACH_MEDIA_STALE_HANDLE &&
           oreach_windows_sinks_observation_v2(0,&buffer,nullptr)==OREACH_MEDIA_STALE_HANDLE,
           "Destroyed or missing owner remained readable");
    auto count=events.snapshot().size();std::this_thread::sleep_for(std::chrono::milliseconds(100));
    ensure(events.snapshot().size()==count && IsWindow(window.get()),"Late callback or destroyed caller HWND");
    evidence<<"{\"phase\":\"destroyed\",\"owner\":"<<destroyed<<",\"stale_handle_rejected\":true}\n";
    ensure(bool(evidence),"Cannot finish observation evidence");
}
}
