// SPDX-License-Identifier: GPL-3.0-only
#include "capabilities.h"
#include "common.h"
#include "mode_probe.h"
#include <SDL.h>
#include <future>
#include <map>

namespace oreach::windows {
namespace {
struct ProbeCache {
    DecoderProbe probe;
    std::wstring environment;
    uint64_t checked = 0;
    uint64_t generation = 0;
    bool refresh_after_active = false;
};
void refresh(ProbeCache& cache, int width, int height) {
    const auto environment = decoder_probe_environment();
    const auto now = clock_us();
    if (!cache.refresh_after_active && cache.checked && environment == cache.environment && now - cache.checked < 5000000) return;
    DecoderProbe next;
    for (size_t i = 0; i < decoder_probe_modes.size(); ++i) next.modes[i].mode = decoder_probe_modes[i];
    if (environment.empty()) {
        next.reason = "desktop_output_unavailable";
    } else {
        try {
            next = std::async(std::launch::async, probe_decoder_modes, width, height).get();
            if (decoder_probe_environment() != environment) {
                next.reason = "desktop_output_changed_during_probe";
                next.audio = false;
            }
        } catch (const std::exception&) {
            next = DecoderProbe{};
            for (size_t i = 0; i < decoder_probe_modes.size(); ++i) next.modes[i].mode = decoder_probe_modes[i];
            next.reason = "capability_probe_exception";
        }
    }
    // 失败同样替换旧快照，不能借旧的成功结果放行下一次启动。
    cache.probe = std::move(next);
    cache.environment = environment;
    cache.checked = clock_us();
    cache.refresh_after_active = false;
    const auto diagnostic = decoder_probe_diagnostic(cache.probe, ++cache.generation);
    SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, "OREACH_DECODER_MODE_PROBE %s", diagnostic.c_str());
}
}

std::string capabilities(bool active, int width, int height) {
    // 公共入口持有 owners_mutex，覆盖整个查询；新 sink 无法在探测期间创建。
    // 启动前可以探测，播放期间只取当前输出环境中的精确尺寸记录。
    static std::map<std::pair<int, int>, ProbeCache> caches;
    static std::wstring last_environment;
    const auto environment = decoder_probe_environment();
    if (environment != last_environment) {
        caches.clear();
        last_environment = environment;
    }
    const auto size = std::pair {width, height};
    if (caches.find(size) == caches.end() && caches.size() >= 66) caches.clear();
    auto& cache = caches[size];
    if (active) cache.refresh_after_active = true;
    else refresh(cache, width, height);
    const auto& cached = cache.probe;
    const bool video = cached.available();
    const std::string reason = video ? "null" :
        "{\"code\":\"decoder_unavailable\",\"stage\":\"present\",\"detail\":" + quote(cached.reason) +
        ",\"retryable\":true,\"upstream_code\":null}";
    // 仅投影从默认30起连续接受的完整候选；遇洞截断，不代表持续呈现吞吐。
    const auto codec = [](const DecoderProbe& probe) {
        const auto& mode = probe.modes.front().mode;
        const char* implementation = mode.width == 1280 && mode.height == 720 ? decoder_probe_implementation : "moonlight-ffmpeg-h264-display-config-v1";
        return "{\"codec\":\"h264\",\"max_width\":" + std::to_string(mode.width) + ",\"max_height\":" + std::to_string(mode.height) +
            ",\"max_fps\":" + std::to_string(probe.max_fps()) + ",\"bit_depths\":[8],\"hdr\":false,\"hardware\":" +
            (probe.hardware() ? "true" : "false") + ",\"implementation\":" + quote(implementation) + "}";
    };
    const std::string codecs = video ? "[" + codec(cached) + "]" : "[]";
    return "{\"compiled\":true,\"available\":" + std::string(video ? "true" : "false") + ",\"reason\":" + reason +
        ",\"permissions\":[],\"max_sessions\":1,\"codecs\":" + codecs + ","
        "\"input\":{\"relative_mouse\":true,\"absolute_mouse\":true,\"mouse_buttons\":true,\"scroll\":true,\"raw_keyboard\":true,\"text\":true,\"touch\":false,\"tap\":false,\"drag\":true,\"global_back\":false,\"global_home\":false,\"requires_accessibility\":false},"
        "\"audio\":{\"playback\":" + std::string(cached.audio ? "true" : "false") + ",\"system_capture\":false,\"modes\":" +
        (cached.audio ? "[\"muted\",\"stereo\"]" : "[\"muted\"]") + ",\"sample_rates\":[48000]},\"displays\":[]}";
}
}
