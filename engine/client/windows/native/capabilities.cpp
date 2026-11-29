// SPDX-License-Identifier: GPL-3.0-only
#include "renderer_sdl.h"
#include "h264_probe.h"
#include <future>
#include <opus_multistream.h>
namespace oreach::windows {
struct Probe { bool video=false, audio=false; };
static Probe probe() {
    Probe p;
    SDL_SetMainReady();
    try {
        HDESK desk=OpenInputDesktop(0, FALSE, DESKTOP_READOBJECTS);
        if (!desk) return p; CloseDesktop(desk);
        Decoder decoder;
        auto f=header<oreach_media_video_format_v1>(); f.codec=1; f.width=1280; f.height=720; f.fps=60; f.bit_depth=8;
        decoder.open(f,false);
        AccessUnit au{{std::begin(h264_probe),std::end(h264_probe)},{1,1,clock_us(),0},true,0};
        bool decoded=false;
        decoder.decode(au,[&](Decoded frame){ decoded=frame.frame->width==1280 && frame.frame->height==720; });
        if (!decoded || SDL_InitSubSystem(SDL_INIT_VIDEO)!=0) return p;
        SDL_Window* w=SDL_CreateWindow("Oreach capability probe",0,0,32,32,SDL_WINDOW_HIDDEN);
        SDL_Renderer* renderer=w?SDL_CreateRenderer(w,-1,SDL_RENDERER_SOFTWARE):nullptr;
        SDL_Texture* texture=renderer?SDL_CreateTexture(renderer,SDL_PIXELFORMAT_IYUV,SDL_TEXTUREACCESS_STREAMING,1280,720):nullptr;
        p.video=texture!=nullptr;
        if(texture) SDL_DestroyTexture(texture);
        if(renderer) SDL_DestroyRenderer(renderer);
        if(w) SDL_DestroyWindow(w);
        SDL_QuitSubSystem(SDL_INIT_VIDEO);
        if(SDL_InitSubSystem(SDL_INIT_AUDIO)==0) {
            int err=0; unsigned char mapping[]{0,1};
            OpusMSDecoder* opus=opus_multistream_decoder_create(48000,2,1,1,mapping,&err);
            SDL_AudioSpec wanted{}, have{}; wanted.freq=48000;wanted.channels=2;wanted.format=AUDIO_F32SYS;wanted.samples=512;
            SDL_AudioDeviceID id=SDL_OpenAudioDevice(nullptr,0,&wanted,&have,0);
            p.audio=id && opus && err==OPUS_OK;
            if(id) SDL_CloseAudioDevice(id);
            if(opus) opus_multistream_decoder_destroy(opus);
            SDL_QuitSubSystem(SDL_INIT_AUDIO);
        }
    } catch (...) { p.video=false; }
    return p;
}
std::string capabilities(bool active) {
    // 长度查询和重试共用探测快照，活跃会话不争用 SDL 事件线程。
    static Probe cached; static uint64_t checked=0;
    if(!active && (checked==0 || clock_us()-checked>5000000)) {
        cached=std::async(std::launch::async,probe).get(); checked=clock_us();
    }
    std::string reason=cached.video?"null":"{\"code\":\"decoder_unavailable\",\"stage\":\"present\",\"detail\":\"H264 or desktop output probe unavailable\",\"retryable\":true,\"upstream_code\":null}";
    return "{\"compiled\":true,\"available\":"+std::string(cached.video?"true":"false")+",\"reason\":"+reason+
        ",\"permissions\":[],\"max_sessions\":1,\"codecs\":[{\"codec\":\"h264\",\"max_width\":4096,\"max_height\":2160,\"max_fps\":120,\"bit_depths\":[8],\"hdr\":false,\"hardware\":false,\"implementation\":\"ffmpeg-h264-software\"}],"
        "\"input\":{\"relative_mouse\":true,\"absolute_mouse\":true,\"mouse_buttons\":true,\"scroll\":true,\"raw_keyboard\":true,\"text\":true,\"touch\":false,\"tap\":false,\"drag\":true,\"global_back\":false,\"global_home\":false,\"requires_accessibility\":false},"
        "\"audio\":{\"playback\":"+std::string(cached.audio?"true":"false")+",\"system_capture\":false,\"modes\":"+
        (cached.audio?"[\"muted\",\"stereo\"]":"[\"muted\"]")+",\"sample_rates\":[48000]},\"displays\":[]}";
}
}
