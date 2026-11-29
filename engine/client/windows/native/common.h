// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "oreach_media_v1.h"
#include <atomic>
#include <chrono>
#include <cstring>
#include <stdexcept>
#include <string>
#include <string_view>
#include <sstream>

namespace oreach::windows {
template<class T> T header() { T v{}; v.abi_version = 1; v.struct_size = sizeof(T); return v; }
template<class T> bool valid(const T* v) { return v && v->abi_version == 1 && v->struct_size == sizeof(T); }
inline uint64_t clock_us() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}
struct Failure : std::runtime_error {
    int32_t code; uint32_t stage;
    Failure(int32_t c, uint32_t s, const char* text) : std::runtime_error(text), code(c), stage(s) {}
};
inline void require(bool ok, int32_t code, uint32_t stage, const char* text) {
    if (!ok) throw Failure(code, stage, text);
}
inline bool valid_bytes(const oreach_media_bytes_v1& b, uint64_t max) {
    return valid(&b) && b.len <= max && (b.len == 0 || b.data);
}
inline bool same(const oreach_media_context_v1& a, const oreach_media_context_v1& b) {
    return valid(&a) && a.media_id == b.media_id && a.wire_media_id == b.wire_media_id && a.generation == b.generation;
}
inline std::string quote(std::string_view s) {
    std::string out = "\"";
    for (unsigned char c : s) {
        if (c == '"' || c == '\\') { out += '\\'; out += char(c); }
        else if (c < 32) { const char* h = "0123456789abcdef"; out += "\\u00"; out += h[c >> 4]; out += h[c & 15]; }
        else out += char(c);
    }
    return out + '"';
}
inline int32_t result(oreach_media_error_v1* e, int32_t code = 0, uint32_t stage = 0, std::string_view detail = {}) noexcept {
    if (valid(e)) {
        e->code = code; e->stage = stage; e->upstream_code = 0; e->has_upstream_code = 0;
        if (valid(&e->detail)) {
            e->detail.written = detail.size();
            if (e->detail.data && e->detail.capacity >= detail.size()) std::memcpy(e->detail.data, detail.data(), detail.size());
        }
    }
    return code;
}
template<class F> int32_t boundary(oreach_media_error_v1* e, F&& f) noexcept {
    try { f(); return result(e); }
    catch (const Failure& x) { return result(e, x.code, x.stage, x.what()); }
    catch (...) { return result(e, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_REQUEST, "Windows media internal failure"); }
}
inline void output(oreach_media_buffer_v1* b, const std::string& s) {
    require(valid(b) && (!b->capacity || b->data), -2, 1, "Invalid output buffer");
    b->written = s.size();
    require(b->capacity >= s.size(), -1, 1, "Output buffer too small");
    if (!s.empty()) std::memcpy(b->data, s.data(), s.size());
}
inline const char* code_name(int32_t code) {
    switch (code) {
    case -2: return "invalid_input"; case -3: return "unsupported";
    case -4: return "busy"; case -7: return "stale_handle";
    case -8: return "invalid_state"; case -12: return "decoder_unavailable";
    case -13: return "audio_unavailable"; case -26: return "io";
    case -27: return "internal"; default: return "native_failure";
    }
}
struct Events {
    oreach_media_context_v1 context;
    oreach_media_events_v1 table;
    void emit(uint32_t kind, uint64_t index = 0, uint64_t pts = 0, uint64_t value = 0,
              const std::string& payload = {}, int32_t status = 0) const {
        auto e = header<oreach_media_event_v1>(); e.context = context;
        e.kind = kind; e.status = status; e.frame_index = index; e.pts_us = pts; e.value = value;
        if (kind == OREACH_MEDIA_EVENT_FRAME_PRESENTED || kind == OREACH_MEDIA_EVENT_AUDIO_PLAYED) e.monotonic_us = clock_us();
        e.payload = header<oreach_media_bytes_v1>();
        e.payload.data = reinterpret_cast<const uint8_t*>(payload.data()); e.payload.len = payload.size();
        table.on_event(table.userdata, &e);
    }
    void failure(int32_t status, const char* code, const char* stage, const char* detail) const {
        emit(OREACH_MEDIA_EVENT_ERROR, 0, 0, 0,
             "{\"schema_version\":1,\"error\":{\"code\":" + quote(code) + ",\"stage\":" + quote(stage) +
             ",\"detail\":" + quote(detail) + ",\"retryable\":false,\"upstream_code\":null}}", status);
    }
};
struct Counters {
    std::atomic<uint64_t> received{0}, decoded{0}, presented{0}, dropped{0}, age{0};
    std::atomic<uint64_t> audio_packets{0}, audio_decoded{0}, audio_played{0};
};
}
