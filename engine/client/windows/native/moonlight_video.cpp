// SPDX-License-Identifier: GPL-3.0-only
#include "moonlight_video.h"
#include "moonlight_observer.h"
#include "gap/playback.h"
#include "streaming/video/ffmpeg.h"
#include "mode_probe_session.h"
#include <climits>
namespace oreach::windows {
Video::~Video() { stop();cleanup(); }
void Video::options(bool hardware,bool native_input,oreach_windows_input_v1 callback,void* userdata) {
    std::lock_guard lock(control_);require(!configured_,-8,10,"Video options require idle sink");
    hardware_=hardware;input_.configure(native_input,callback,userdata);
}
void Video::setup(const oreach_media_video_format_v1& f) {
    std::lock_guard lock(control_);require(!configured_,-8,10,"Video already configured");
    require(valid(&f) && f.reserved==0 && f.width>0 && f.width<=INT_MAX && f.height>0 && f.height<=INT_MAX && f.fps>0 && f.fps<=INT_MAX && f.colorspace<=2,-2,10,"Invalid video format");
    require((f.codec==OREACH_MEDIA_CODEC_H264 || f.codec==OREACH_MEDIA_CODEC_HEVC || f.codec==OREACH_MEDIA_CODEC_AV1) && f.bit_depth==8 && f.hdr==0,-3,10,"Only H264/HEVC/AV1 SDR 8-bit are supported");
    require(f.codec==OREACH_MEDIA_CODEC_H264 || hardware_,-3,10,"HEVC/AV1 require hardware decoding");
    format_=f;bridge_=std::make_unique<MoonlightBridge>(events_,counters_,&observation_);
    configured_=true;stopping_=false;started_=false;
    std::promise<void> ready;auto future=ready.get_future();
    thread_=std::thread(&Video::run,this,std::move(ready));future.get();
}
void Video::start() {
    std::lock_guard lock(control_);
    require(configured_ && !stopping_ && !started_,-8,10,"Video not ready");started_=true;
}
int Video::submit(const oreach_media_video_frame_v1& f) {
    require(valid(&f) && same(f.context,events_.context) && valid_bytes(f.bytes,32*1024*1024) && f.bytes.len && f.colorspace<=2 && !(f.flags&~OREACH_MEDIA_FRAME_KEY),-2,10,"Invalid video access unit");
    if(stopping_)return 0;
    require(started_,-8,10,"Video has not started");
    return bridge_->submit(f,format_.codec);
}
void Video::run(std::promise<void> ready) noexcept {
    bool ready_sent=false;
    try {
        WindowSurface surface;surface.open(hwnd_,int(format_.width),int(format_.height));
        observerWindow(hwnd_);
        const auto codec=format_.codec==OREACH_MEDIA_CODEC_AV1?DecoderCodec::Av1:
            (format_.codec==OREACH_MEDIA_CODEC_HEVC?DecoderCodec::Hevc:DecoderCodec::H264);
        DECODER_PARAMETERS params{};params.window=surface.window();
        params.videoFormat=codec==DecoderCodec::Av1?VIDEO_FORMAT_AV1_MAIN8:
            (codec==DecoderCodec::Hevc?VIDEO_FORMAT_H265:VIDEO_FORMAT_H264);
        params.width=int(format_.width);params.height=int(format_.height);params.frameRate=int(format_.fps);
        params.vds=codec!=DecoderCodec::H264?StreamingPreferences::VDS_FORCE_HARDWARE:
            (hardware_?StreamingPreferences::VDS_AUTO:StreamingPreferences::VDS_FORCE_SOFTWARE);
        params.renderer=StreamingPreferences::RS_AUTO;params.enableVsync=true;params.enableFramePacing=true;
        auto create=[&] {
            auto decoder=std::make_unique<FFmpegVideoDecoder>(false);
            require(decoder->initialize(&params),-12,10,"Moonlight decoder/renderer initialization failed");
            require(codec==DecoderCodec::H264 || decoder_hardware_mode(*decoder,
                {int(format_.width),int(format_.height),int(format_.fps)},codec),
                -12,10,"Exact hardware decoder configuration unavailable");
            return decoder;
        };
        // 先销毁补偿线程，释放其持有的硬件帧，然后再销毁解码器的设备锁。
        std::unique_ptr<FFmpegVideoDecoder> decoder;
        gap::Playback playback(*bridge_, hwnd_, int(format_.fps));
        decoder=create();
        input_.focus((SDL_GetWindowFlags(surface.window())&SDL_WINDOW_INPUT_FOCUS)!=0);
        ready.set_value();ready_sent=true;
        int last_width=0,last_height=0,last_display=SDL_GetWindowDisplayIndex(surface.window());
        SDL_GetWindowSizeInPixels(surface.window(),&last_width,&last_height);
        while(!stopping_) {
            if(!IsWindow(hwnd_)) {events_.emit(OREACH_MEDIA_EVENT_STOP_REQUESTED,0,0,0,"\"surface_lost\"");stop();break;}
            bool reset=false;SDL_Event event;
            while(SDL_PollEvent(&event)) {
                if(event.type==SDL_RENDER_DEVICE_RESET || event.type==SDL_RENDER_TARGETS_RESET)reset=true;
                if(event.type==SDL_USEREVENT && event.user.code==SDL_CODE_FRAME_READY)decoder->renderFrameOnMainThread();
                if(started_)input_.handle(event,surface,int(format_.width),int(format_.height));
            }
            int width=0,height=0;SDL_GetWindowSizeInPixels(surface.window(),&width,&height);
            int display=SDL_GetWindowDisplayIndex(surface.window());
            WINDOW_STATE_CHANGE_INFO change{};change.window=surface.window();change.width=width;change.height=height;change.displayIndex=display;
            if(width>0 && height>0 && (width!=last_width || height!=last_height))change.stateChangeFlags|=WINDOW_STATE_CHANGE_SIZE;
            if(display!=last_display)change.stateChangeFlags|=WINDOW_STATE_CHANGE_DISPLAY;
            if(change.stateChangeFlags && !decoder->notifyWindowChanged(&change))reset=true;
            last_width=width;last_height=height;last_display=display;
            if(reset && !stopping_) {
                // 仅响应上游恢复/窗口变化请求；先 join，再释放待完成输入和重建。
                bridge_->suspendObservation();
                playback.detach();
                decoder.reset();bridge_->resetDecoder();observerWindow(hwnd_);
                playback.attach();
                decoder=create();bridge_->requestIdr();
            }
            playback.refresh(surface);
            SDL_Delay(2);
        }
        playback.detach();
        bridge_->stop();decoder.reset();bridge_->resetDecoder();bridge_->stats();
        input_.release();observerWindow(nullptr);
    } catch(const std::exception& e) {
        // 栈展开已销毁 decoder（含线程和 pacer），此时才能完成未消费输入。
        stopping_=true;started_=false;bridge_->stop();bridge_->resetDecoder();observerWindow(nullptr);
        if(!ready_sent) {try{ready.set_exception(std::current_exception());}catch(...) {}}
        else {try{events_.failure(-12,"decoder_unavailable","decode",e.what());}catch(...) {}}
        try{input_.release();}catch(...) {}
    }
}
void Video::stop() noexcept { stopping_=true;started_=false;if(bridge_)bridge_->stop(); }
void Video::cleanup() {
    std::lock_guard lock(control_);stop();
    if(thread_.joinable())thread_.join();
    bridge_.reset();configured_=false;
}
bool Video::clean() {std::lock_guard lock(control_);return !configured_ && !thread_.joinable();}
void Video::readback(const std::wstring& path) {
    std::lock_guard lock(control_);require(bridge_ && !stopping_,-8,11,"No active renderer");bridge_->readback(path);
}
}
