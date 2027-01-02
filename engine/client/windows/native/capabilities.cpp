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
    std::array<DecoderProbe, decoder_probe_codecs.size()> probes{};
    std::wstring environment;
    uint64_t checked = 0;
    uint64_t generation = 0;
    bool refresh_after_active = false;
};
DecoderProbe failed_probe(int width, int height, DecoderCodec codec, const char* reason) {
    DecoderProbe result;
    result.codec = codec; result.reason = reason;
    for (size_t i = 0; i < result.modes.size(); ++i) result.modes[i].mode = {width, height, decoder_probe_modes[i].fps};
    return result;
}
void refresh(ProbeCache& cache, int width, int height) {
    const auto environment = decoder_probe_environment();
    const auto now = clock_us();
    if (!cache.refresh_after_active && cache.checked && environment == cache.environment && now - cache.checked < 5000000) return;
    // No simultaneous hardware decoder probes: each joins and releases SDL/decoder resources first.
    for (size_t i = 0; i < cache.probes.size(); ++i) {
        const auto codec = decoder_probe_codecs[i];
        auto next = failed_probe(width, height, codec, "desktop_output_unavailable");
        if (!environment.empty()) {
            try {
                next = std::async(std::launch::async, probe_decoder_modes, width, height, codec).get();
            } catch (const std::exception&) {
                next = failed_probe(width, height, codec, "capability_probe_exception");
            }
        }
        cache.probes[i] = std::move(next);
    }
    // An output change invalidates every codec in this snapshot, never retain old successes.
    if (decoder_probe_environment() != environment) {
        for (size_t i = 0; i < cache.probes.size(); ++i) {
            cache.probes[i] = failed_probe(width, height, decoder_probe_codecs[i], "desktop_output_changed_during_probe");
        }
    }
    cache.environment = environment;
    cache.checked = clock_us();
    cache.refresh_after_active = false;
    ++cache.generation;
    for (const auto& probe : cache.probes) {
        const auto diagnostic = decoder_probe_diagnostic(probe, cache.generation);
        const char* marker = probe.codec == DecoderCodec::H264 ? "OREACH_DECODER_MODE_PROBE" : "OREACH_DECODER_HARDWARE_MODE_PROBE";
        SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, "%s %s", marker, diagnostic.c_str());
    }
}
std::string codec_record(DecoderCodec codec, DecoderMode mode, bool hardware, const char* implementation) {
    return "{\"codec\":" + quote(decoder_codec_name(codec)) + ",\"max_width\":" + std::to_string(mode.width) +
        ",\"max_height\":" + std::to_string(mode.height) + ",\"max_fps\":" + std::to_string(mode.fps) +
        ",\"bit_depths\":[8],\"hdr\":false,\"hardware\":" + (hardware ? "true" : "false") +
        ",\"implementation\":" + quote(implementation) + "}";
}
}

std::string capabilities(bool active, int width, int height) {
    // The public entry holds owners_mutex, excluding new sinks for the entire query.
    // During playback only cached evidence for the current output and exact size is consumed.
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
    const auto& h264 = cache.probes.front();
    std::string codecs;
    const auto append = [&](const std::string& record) {
        if (!codecs.empty()) codecs += ',';
        codecs += record;
    };
    for (const auto& probe : cache.probes) {
        if (probe.codec == DecoderCodec::H264) {
            // Keep the legacy continuous H264 envelope and implementation identity compatible.
            const int fps = probe.max_fps();
            if (!fps) continue;
            const auto& mode = probe.modes.front().mode;
            const char* implementation = mode.width == 1280 && mode.height == 720 ?
                decoder_probe_implementation : "moonlight-ffmpeg-h264-display-config-v1";
            append(codec_record(probe.codec, {mode.width, mode.height, fps}, probe.hardware(), implementation));
        } else {
            // HEVC/AV1 max_* fields are exact probed tuples, not an inferred rectangle.
            for (const auto& row : probe.modes) if (row.configured() && row.hardware) {
                append(codec_record(probe.codec, row.mode, true, decoder_hardware_probe_implementation));
            }
        }
    }
    const bool video = !codecs.empty();
    const std::string reason = video ? "null" :
        "{\"code\":\"decoder_unavailable\",\"stage\":\"present\",\"detail\":" + quote(h264.reason) +
        ",\"retryable\":true,\"upstream_code\":null}";
    return "{\"compiled\":true,\"available\":" + std::string(video ? "true" : "false") + ",\"reason\":" + reason +
        ",\"permissions\":[],\"max_sessions\":1,\"codecs\":[" + codecs + "],"
        "\"input\":{\"relative_mouse\":true,\"absolute_mouse\":true,\"mouse_buttons\":true,\"scroll\":true,\"raw_keyboard\":true,\"text\":true,\"touch\":false,\"tap\":false,\"drag\":true,\"global_back\":false,\"global_home\":false,\"requires_accessibility\":false},"
        "\"audio\":{\"playback\":" + std::string(h264.audio ? "true" : "false") + ",\"system_capture\":false,\"modes\":" +
        (h264.audio ? "[\"muted\",\"stereo\"]" : "[\"muted\"]") + ",\"sample_rates\":[48000]},\"displays\":[]}";
}
}
