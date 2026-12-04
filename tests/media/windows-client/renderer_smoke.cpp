// SPDX-License-Identifier: GPL-3.0-only
#include "common.h"
#include "windows_control.h"
#include "test_window.h"
#include <opus_multistream.h>
#include <atomic>
#include <algorithm>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <mutex>
#include <set>
#include <vector>
#include <cstdlib>
extern "C" {
#include <libavcodec/avcodec.h>
}
using namespace oreach::windows;
struct SinkCleanup {
    uint64_t& owner; oreach_media_video_sink_v1& video; oreach_media_audio_sink_v1& audio;
    ~SinkCleanup() {
        if (!owner) return;
        video.stop(video.userdata); audio.stop(audio.userdata);
        video.cleanup(video.userdata,nullptr); audio.cleanup(audio.userdata,nullptr);
        oreach_media_windows_sinks_destroy_v1(owner,nullptr);
    }
};
struct Evidence {
    std::atomic<uint64_t> presented{0},decoded{0},played{0},first{0},last{0},failures{0},idr{0};
    std::mutex mutex;std::set<uint64_t> unique;
    std::ofstream log;
    uint64_t start=clock_us();
};
static void OREACH_MEDIA_CALL event(void* user,const oreach_media_event_v1* e) {
    auto& s=*static_cast<Evidence*>(user);
    std::lock_guard lock(s.mutex);
    s.log<<"{\"kind\":"<<e->kind<<",\"frame_index\":"<<e->frame_index<<",\"pts_us\":"<<e->pts_us<<",\"monotonic_us\":"<<e->monotonic_us<<",\"value\":"<<e->value<<"}\n";
    if(e->kind==OREACH_MEDIA_EVENT_FRAME_DECODED) ++s.decoded;
    if(e->kind==OREACH_MEDIA_EVENT_FRAME_PRESENTED) { ++s.presented;s.unique.insert(e->frame_index);s.last=e->pts_us;if(!s.first)s.first=clock_us(); }
    if(e->kind==OREACH_MEDIA_EVENT_AUDIO_PLAYED)s.played=e->value;
    if(e->kind==OREACH_MEDIA_EVENT_IDR_REQUESTED)++s.idr;
    if(e->kind==OREACH_MEDIA_EVENT_ERROR) { ++s.failures;s.log.write(reinterpret_cast<const char*>(e->payload.data),std::streamsize(e->payload.len));s.log<<'\n'; }
}
static void check(int rc) { if(rc!=0 && rc!=OREACH_MEDIA_NEED_IDR)throw std::runtime_error("sink failure "+std::to_string(rc)); }
struct EncodedFrame { std::vector<uint8_t> bytes; bool key; };
static std::vector<EncodedFrame> access_units(const std::filesystem::path& path) {
    std::ifstream input(path,std::ios::binary);require(bool(input),-26,1,"Missing H264 fixture");
    std::vector<uint8_t> data((std::istreambuf_iterator<char>(input)),{});size_t size=data.size();data.resize(size+AV_INPUT_BUFFER_PADDING_SIZE);
    const AVCodec* codec=avcodec_find_decoder(AV_CODEC_ID_H264);AVCodecContext* ctx=avcodec_alloc_context3(codec);
    AVCodecParserContext* parser=av_parser_init(AV_CODEC_ID_H264);require(ctx && parser,-12,10,"H264 fixture parser unavailable");
    std::vector<EncodedFrame> frames;size_t offset=0;
    while(offset<size) {
        uint8_t* out=nullptr;int length=0;
        int consumed=av_parser_parse2(parser,ctx,&out,&length,data.data()+offset,int(size-offset),AV_NOPTS_VALUE,AV_NOPTS_VALUE,0);
        require(consumed>=0 && (consumed || length),-25,10,"Fixture parse stalled");offset+=consumed;
        if(length)frames.push_back({{out,out+length},parser->key_frame==1});
    }
    uint8_t* out=nullptr;int length=0;av_parser_parse2(parser,ctx,&out,&length,nullptr,0,AV_NOPTS_VALUE,AV_NOPTS_VALUE,0);
    if(length)frames.push_back({{out,out+length},parser->key_frame==1});
    av_parser_close(parser);avcodec_free_context(&ctx);return frames;
}
static void run(const std::filesystem::path& fixture,const std::filesystem::path& output,int round,bool hardware,bool audio) {
    auto frames=access_units(fixture);require(frames.size()>=900,-2,1,"Fixture must contain 30 seconds at 30fps");
    require(frames.front().key && std::any_of(frames.begin(),frames.end(),[](const auto& f){return !f.key;}),-2,1,"Fixture must contain IDR and inter frames");
    Evidence evidence;evidence.log.open(output/("events-"+std::to_string(round)+".jsonl"));
    TestWindow window;
    auto context=header<oreach_media_context_v1>();context.media_id=round;context.wire_media_id=round;context.generation=1;
    auto binding=header<oreach_media_platform_binding_v1>();binding.kind=1;binding.native_object=window.get();
    auto events=header<oreach_media_events_v1>();events.userdata=&evidence;events.on_event=event;
    auto video=header<oreach_media_video_sink_v1>();auto sound=header<oreach_media_audio_sink_v1>();uint64_t owner=0;
    check(oreach_media_windows_sinks_create_v1(&binding,&context,&events,&owner,&video,&sound,nullptr));
    SinkCleanup cleanup{owner,video,sound};
    check(oreach_windows_sinks_options_v1(owner,hardware,!audio,0,nullptr,nullptr,nullptr));
    if(audio) check(oreach_windows_sinks_set_volume_v1(context.media_id,context.generation,0,nullptr));
    auto vf=header<oreach_media_video_format_v1>();vf.codec=1;vf.width=1280;vf.height=720;vf.fps=30;vf.bit_depth=8;vf.colorspace=1;
    check(video.setup(video.userdata,&vf,nullptr));
    require(oreach_media_windows_sinks_destroy_v1(owner,nullptr)==OREACH_MEDIA_BUSY,-25,1,"Active destroy must return busy");
    auto af=header<oreach_media_audio_format_v1>();af.sample_rate=48000;af.channels=2;af.streams=1;af.coupled_streams=1;af.samples_per_frame=960;af.channel_mask=3;af.mapping[1]=1;
    check(sound.setup(sound.userdata,&af,nullptr));check(video.start(video.userdata,nullptr));check(sound.start(sound.userdata,nullptr));
    if(audio) check(oreach_windows_sinks_set_volume_v1(context.media_id,context.generation,100,nullptr));
    int err=0;OpusMSEncoder* encoder=opus_multistream_encoder_create(48000,2,1,1,af.mapping,OPUS_APPLICATION_AUDIO,&err);
    require(encoder && err==OPUS_OK,-13,12,"Opus fixture encoder unavailable");
    std::vector<float> pcm(1920);std::vector<uint8_t> opus(4096);uint64_t audio_index=0;
    evidence.start=clock_us();
    for(size_t i=0;i<900;++i) {
        auto deadline=evidence.start+i*1000000/30;
        while(clock_us()<deadline)std::this_thread::sleep_for(std::chrono::milliseconds(1));
        if(i==300)window.resize(1000,800);
        if(i==600)window.resize(1100,650);
        if(i==5 || i==450 || i==895) {
            auto path=(output/("render-"+std::to_string(round)+"-"+std::to_string(i)+".bmp")).u8string();
            auto b=header<oreach_media_bytes_v1>();b.data=reinterpret_cast<const uint8_t*>(path.data());b.len=path.size();
            check(oreach_windows_sinks_readback_v1(owner,&b,nullptr));
        }
        auto p=header<oreach_media_video_frame_v1>();p.context=context;p.bytes=header<oreach_media_bytes_v1>();p.bytes.data=frames[i].bytes.data();p.bytes.len=frames[i].bytes.size();
        p.frame_index=i+1;p.pts_us=i*1000000/30;p.flags=frames[i].key?OREACH_MEDIA_FRAME_KEY:0;p.colorspace=1;
        check(video.submit(video.userdata,&p,nullptr));
        while(audio_index*20000 <= i*1000000/30) {
            for(size_t k=0;k<960;++k)pcm[k*2]=pcm[k*2+1]=float(std::sin((audio_index*960+k)*2*3.141592653589793*440/48000)*0.05);
            int size=opus_multistream_encode_float(encoder,pcm.data(),960,opus.data(),int(opus.size()));require(size>0,-13,12,"Opus encode failed");
            auto a=header<oreach_media_audio_packet_v1>();a.context=context;a.bytes=header<oreach_media_bytes_v1>();a.bytes.data=opus.data();a.bytes.len=size;a.sequence=++audio_index;
            check(sound.submit(sound.userdata,&a,nullptr));
        }
        require(!evidence.failures,-25,1,"Asynchronous sink failure");
    }
    auto until=clock_us()+500000;while(clock_us()<until && evidence.presented<900)std::this_thread::sleep_for(std::chrono::milliseconds(5));
    video.stop(video.userdata);sound.stop(sound.userdata);
    check(video.cleanup(video.userdata,nullptr));check(sound.cleanup(sound.userdata,nullptr));
    uint64_t count=evidence.presented, destroyed=owner;
    check(oreach_media_windows_sinks_destroy_v1(owner,nullptr));owner=0;
    require(IsWindow(window.get())!=FALSE,-25,15,"SDL destroyed shell HWND");
    require(oreach_media_windows_sinks_destroy_v1(destroyed,nullptr)==OREACH_MEDIA_STALE_HANDLE,-25,15,"Destroyed owner remained live");
    opus_multistream_encoder_destroy(encoder);
    require(evidence.presented>=60 && evidence.unique.size()>=60 && evidence.first && evidence.first-evidence.start<=10000000,-25,11,"Presentation threshold failed");
    require(!audio || evidence.played>=48000,-13,12,"Audio device did not consume PCM");
    require(audio || !evidence.played,-13,12,"Muted stream reported playback");
    require(evidence.presented==count && !evidence.failures,-25,14,"Late callback or failure");
    std::ofstream summary(output/("smoke-"+std::to_string(round)+".json"));
    summary<<"{\"kind\":\"local_sink_regression\",\"round\":"<<round<<",\"presented_frames\":"<<count
        <<",\"first_frame_ms\":"<<(evidence.first-evidence.start)/1000<<",\"audio_frames_played\":"<<evidence.played
        <<",\"muted\":"<<(audio?"false":"true")<<",\"hwnd_preserved\":true,\"cleanup_completed\":true}\n";
}
int wmain(int argc,wchar_t** argv) {
    try {
        require(argc>=3,-2,1,"Usage: renderer_smoke fixture.h264 absolute-output [hardware] [audio]");
        auto fixture=std::filesystem::path(argv[1]),output=std::filesystem::path(argv[2]);std::filesystem::create_directories(output);
        bool hardware=argc>3 && std::wstring(argv[3])==L"hardware",audio=argc>4 && std::wstring(argv[4])==L"audio";
        if(!audio) require(_putenv_s("SDL_AUDIODRIVER","oreach-no-audio-output")==0,-13,12,"Cannot force muted no-output-device smoke");
        run(fixture,output,1,hardware,audio);run(fixture,output,2,hardware,audio);return 0;
    } catch(const std::exception& e) {std::cerr<<e.what()<<'\n';return 1;}
}
