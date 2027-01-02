// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "oreach_media_v1.h"
#include "oreach_upstream.h"
#include "video_statistics.h"
#include "video_recovery.h"
#include "cursor_mode.h"
extern "C" {
#include "client.h"
#include "http.h"
#include "errors.h"
#include "mkcert.h"
}
#include <nlohmann/json.hpp>
#include <curl/curl.h>
#include <openssl/ssl.h>
#include <openssl/pem.h>
#include <openssl/rand.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>
#include <map>
#include <array>
#include <stdexcept>
#include <cstring>
#include <cmath>
#include <climits>
#include <algorithm>
using Json = nlohmann::json;
#ifdef _WIN32
#define OM_EXPORT extern "C" __declspec(dllexport)
#else
#define OM_EXPORT extern "C" __attribute__((visibility("default")))
#endif
#define OM_INIT(T) T{1, sizeof(T)}
namespace om {
struct Failure : std::exception {
    int code, stage, upstream;
    std::string detail;
    Failure(int c, int s, std::string d, int u=0) : code(c), stage(s), upstream(u), detail(std::move(d)) {}
    const char* what() const noexcept override { return detail.c_str(); }
};
inline void require(bool ok, int code, int stage, const char* detail) {
    if (!ok) throw Failure(code, stage, detail);
}
template<class T> bool valid(const T* p) { return p && p->abi_version==1 && p->struct_size==sizeof(T); }
inline oreach_media_bytes_v1 bytes(const void* p, size_t n) { return {1,sizeof(oreach_media_bytes_v1),(const uint8_t*)p,n}; }
inline uint64_t now_us() { return std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
struct Secret {
    std::vector<uint8_t> data;
    ~Secret() { if (!data.empty()) OPENSSL_cleanse(data.data(),data.size()); }
};
struct Client {
    uint64_t id=0;
    oreach_media_events_v1 events{};
    oreach_media_secret_store_v1 secrets{};
    oreach_media_video_sink_v1 video{};
    oreach_media_audio_sink_v1 audio{};
    oreach_media_context_v1 context{};
    Json config, apps, input_caps;
    std::string address, url_address, secret_namespace, unique_id, fingerprint;
    SERVER_DATA server{};
    STREAM_CONFIGURATION stream{};
    Secret certificate, private_key, server_der, candidate_der;
    std::mutex control, queue_mutex, http_mutex;
    std::condition_variable queue_wake;
    std::deque<Json> input_queue;
    size_t queued_events=0;
    std::thread input_thread, watchdog;
    CURLM* http_multi=nullptr;
    std::atomic<bool> cancelled{false}, starting{false}, connected{false}, input_stop{false}, idr{false};
    std::atomic<uint64_t> deadline{0}, frames{0}, audio_packets{0};
    std::atomic<int> callback_error{0}, callback_stage{0};
    std::atomic<int> transport_error{0};
    bool configured=false, initialized=false, paired=false, launched=false, resume=false, upstream_active=false;
    bool video_setup=false, audio_setup=false, video_clean=false, audio_clean=false;
    uint32_t last_frame=0; uint64_t frame_epoch=0;
    VideoPacketStatistics video_packets;
    VideoReceiveStatistics video_receive;
    uint64_t last_video_feedback_us=0;
    std::atomic<uint64_t> video_bytes{0}, first_video_packet_us{0}, last_video_packet_us{0}, last_video_frame_us{0}, video_queue_age_us{0};
    VideoRecovery video_recovery;
    uint64_t last_statistics_us=0; uint32_t video_width=0, video_height=0;
    std::array<uint8_t,512> pressed_keys{};
    std::array<uint8_t,6> pressed_buttons{};
    bool local_cursor=false; // 仅由输入线程读写。
    bool touched=false, fallback_touch=false;
    uint32_t fallback_pointer=0;
};
extern std::atomic<Client*> active;
std::shared_ptr<Client> lookup(uint64_t id);
void keys(const Json& j, std::initializer_list<const char*> fields);
uint64_t number(const Json& j, const char* key, uint64_t min, uint64_t max);
std::string string(const Json& j,const char* key,size_t max);
Json parse(const oreach_media_bytes_v1* value);
void version(const Json& j);
int status(oreach_media_error_v1* out,int code,int stage,const char* detail,int upstream=0);
int copy_buffer(oreach_media_buffer_v1* out,const void* p,size_t n);
void emit(Client& c,uint32_t kind,const Json* payload=nullptr,int status=0);
void emit_error(Client& c,int code,int stage,const char* detail,int upstream=0);
void cancelled(Client& c,int stage);
void begin(Client& c);
void end(Client& c);
void interrupt(Client& c);
void init_http();
void init_identity(Client& c);
int read_secret(Client& c,const std::string& key,Secret& value);
void write_secret(Client& c,const std::string& key,const std::vector<uint8_t>& value);
void free_server(Client& c);
void init_callbacks(Client& c,CONNECTION_LISTENER_CALLBACKS& cl,DECODER_RENDERER_CALLBACKS& dr,AUDIO_RENDERER_CALLBACKS& ar);
void cleanup_sinks(Client& c);
void start_inputs(Client& c);
void stop_inputs(Client& c);
void validate_inputs(Client& c,const Json& request);
void input_loop(Client* c);
void poll_video(Client& c);
void poll_video_feedback(Client& c,uint64_t now_us);
void release_inputs(Client& c);
void validate_configuration(Client& c,const Json& j);
inline const char* code_name(int c) {
    static const char* names[]={"invalid_input","unsupported","busy","unauthorized","stale_generation","stale_handle","invalid_state","permission_denied","permission_required","capture_unavailable","decoder_unavailable","audio_unavailable","port_in_use","mtu_unsupported","pairing_failed","pairing_cancelled","pairing_ambiguous","certificate_changed","app_not_found","timeout","cancelled","transport_closed","queue_full","native_failure","io","internal"};
    return c<=-2 && c>=-27 ? names[-c-2] : "native_failure";
}
inline const char* stage_name(int s) {
    static const char* names[]={"request","authorization","permission","host_prepare","route","pairing","app_list","launch","negotiation","decode","present","audio","input","stop","registry"};
    return s>=1 && s<=15 ? names[s-1] : "request";
}
template<class F> int boundary(oreach_media_error_v1* error,F&& f) noexcept {
    try { f(); return status(error,0,0,""); }
    catch(const Failure& e) { return status(error,e.code,e.stage,e.detail.c_str(),e.upstream); }
    catch(const std::bad_alloc&) { return status(error,-27,1,"内存分配失败"); }
    catch(...) { return status(error,-2,1,"媒体参数或本地依赖无效"); }
}
}
