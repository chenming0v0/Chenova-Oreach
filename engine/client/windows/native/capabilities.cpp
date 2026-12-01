// SPDX-License-Identifier: GPL-3.0-only
#include "common.h"
#include "streaming/video/ffmpeg.h"
#include <windows.h>
#include <future>
#include <climits>
#include <opus_multistream.h>
namespace oreach::windows {
struct Probe { bool video=false,audio=false;int width=INT_MAX,height=INT_MAX; };
static Probe probe() {
    Probe p;SDL_SetMainReady();
    HDESK desk=OpenInputDesktop(0,FALSE,DESKTOP_READOBJECTS);
    if(!desk)return p;CloseDesktop(desk);
    if(SDL_InitSubSystem(SDL_INIT_VIDEO)==0) {
        SDL_Window* window=SDL_CreateWindow("Oreach Moonlight capability probe",0,0,1280,720,SDL_WINDOW_HIDDEN);
        if(window) {
            // testOnly 实例使用上游样本解码及 renderer 自检，不创建 pull/pacer 线程。
            FFmpegVideoDecoder decoder(true);
            DECODER_PARAMETERS params{};params.window=window;params.width=1280;params.height=720;
            params.frameRate=60;params.videoFormat=VIDEO_FORMAT_H264;
            params.vds=StreamingPreferences::VDS_FORCE_SOFTWARE;params.renderer=StreamingPreferences::RS_AUTO;
            p.video=decoder.initialize(&params);
            if(p.video) {
                QSize limit=decoder.getDecoderMaxResolution();
                if(limit.width()>0)p.width=limit.width();if(limit.height()>0)p.height=limit.height();
            }
            // 解码器作用域必须在窗口销毁前结束。
        }
        if(window)SDL_DestroyWindow(window);
        SDL_QuitSubSystem(SDL_INIT_VIDEO);
    }
    if(SDL_InitSubSystem(SDL_INIT_AUDIO)==0) {
        int err=0;unsigned char mapping[]{0,1};
        OpusMSDecoder* opus=opus_multistream_decoder_create(48000,2,1,1,mapping,&err);
        SDL_AudioSpec wanted{},have{};wanted.freq=48000;wanted.channels=2;wanted.format=AUDIO_F32SYS;wanted.samples=512;
        SDL_AudioDeviceID id=SDL_OpenAudioDevice(nullptr,0,&wanted,&have,0);
        p.audio=id && opus && err==OPUS_OK;
        if(id)SDL_CloseAudioDevice(id);if(opus)opus_multistream_decoder_destroy(opus);
        SDL_QuitSubSystem(SDL_INIT_AUDIO);
    }
    return p;
}
std::string capabilities(bool active) {
    static Probe cached;static uint64_t checked=0;
    if(!active && (checked==0 || clock_us()-checked>5000000)) {
        cached=std::async(std::launch::async,probe).get();checked=clock_us();
    }
    std::string reason=cached.video?"null":"{\"code\":\"decoder_unavailable\",\"stage\":\"present\",\"detail\":\"Moonlight H264 or desktop output probe unavailable\",\"retryable\":true,\"upstream_code\":null}";
    // ABI 要求整数上限；未知上限用底层 int 表达范围，实际尺寸由 initialize 检查。
    return "{\"compiled\":true,\"available\":"+std::string(cached.video?"true":"false")+",\"reason\":"+reason+
        ",\"permissions\":[],\"max_sessions\":1,\"codecs\":[{\"codec\":\"h264\",\"max_width\":"+std::to_string(cached.width)+
        ",\"max_height\":"+std::to_string(cached.height)+",\"max_fps\":"+std::to_string(INT_MAX)+
        ",\"bit_depths\":[8],\"hdr\":false,\"hardware\":false,\"implementation\":\"moonlight-ffmpeg-h264\"}],"
        "\"input\":{\"relative_mouse\":true,\"absolute_mouse\":true,\"mouse_buttons\":true,\"scroll\":true,\"raw_keyboard\":true,\"text\":true,\"touch\":false,\"tap\":false,\"drag\":true,\"global_back\":false,\"global_home\":false,\"requires_accessibility\":false},"
        "\"audio\":{\"playback\":"+std::string(cached.audio?"true":"false")+",\"system_capture\":false,\"modes\":"+
        (cached.audio?"[\"muted\",\"stereo\"]":"[\"muted\"]")+",\"sample_rates\":[48000]},\"displays\":[]}";
}
}
