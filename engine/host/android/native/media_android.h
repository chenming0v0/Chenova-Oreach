// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "oreach_media_v1.h"
#include "android_hooks.h"
#include "stream_change.h"
#include <jni.h>
#include <nlohmann/json.hpp>
#include <atomic>
#include <condition_variable>
#include <filesystem>
#include <memory>
#include <mutex>
#include <set>
#include <stdexcept>
#include <string>
#include <string_view>
#include <thread>
#include <vector>
namespace logging { class deinit_t; }
namespace platf { class deinit_t; }
namespace oreach::android_host {
using Json = nlohmann::json;
struct Failure : std::runtime_error {
  int code; unsigned stage;
  Failure(int c, unsigned s, const char *m) : std::runtime_error(m), code(c), stage(s) {}
};
template<class T> bool valid(const T *v) { return v && v->abi_version == 1 && v->struct_size == sizeof(T); }
void require(bool ok, int code, unsigned stage, const char *detail);
Json parse(const oreach_media_bytes_v1 *);
void keys(const Json &, std::initializer_list<const char *>);
int output(const std::string &, oreach_media_buffer_v1 *);
int failure(oreach_media_error_v1 *, int, unsigned, const char *) noexcept;
Json error_json(int, unsigned, std::string);
/** @brief 每次调用附着当前线程，绝不跨线程保存 JNIEnv。 */
class Env {
 public:
  explicit Env(JavaVM *);
  ~Env();
  JNIEnv *operator->() const { return env_; }
  JNIEnv *get() const { return env_; }
  void check() const;
 private:
  JavaVM *vm_; JNIEnv *env_ = nullptr; bool attached_ = false;
};
struct PairAttempt {
  Json key;
  std::string certificate;
  bool verified = false;
};
struct StreamConfiguration {
  int width=0, height=0, fps=0, encoder_bitrate_kbps=0;
  uint64_t revision=0;
  std::string codec="h264";
};
/** @brief 单个 C ABI 句柄；control 只串行控制入口，取消独立于该锁。 */
struct Host {
  explicit Host(uint64_t id, oreach_media_events_v1 e);
  ~Host();
  uint64_t handle;
  oreach_media_events_v1 events;
  oreach_media_context_v1 context{1, sizeof(oreach_media_context_v1), 0, 0, 0};
  std::mutex control, mutex, stream_mutex;
  StreamConfiguration pending_stream, accepted_stream;
  StreamLedger stream;
  bool stream_configuring=false, stream_accepted=false;
  unsigned prepare_display_calls=0;
  std::condition_variable wake;
  std::atomic_bool interrupted{false}, ready{false}, prepared{false};
  bool pool_started = false, broadcast_started = false, stopped = false;
  std::atomic_bool runtime_owned{false}, stop_notified{false};
  std::set<uint16_t> listeners;
  Json request, capabilities, snapshot;
  std::filesystem::path state_dir;
  JavaVM *vm = nullptr;
  jobject bridge = nullptr; // registry pin 持有的借用 GlobalRef。
  std::jthread http_thread, rtsp_thread;
  std::shared_ptr<PairAttempt> attempt;
  std::set<std::string> used_attempts;
  std::unique_ptr<logging::deinit_t> log;
  std::unique_ptr<platf::deinit_t> input_guard;
  std::atomic<uint64_t> video_frames{0}, audio_frames{0};
  void emit(unsigned kind, int status = 0, const Json *payload = nullptr);
  void stop_request(const char *reason);
  void interrupt();
  void start(const Json &, const oreach_media_platform_binding_v1 &);
  void join();
  bool authorized();
  jmethodID method(JNIEnv *, const char *, const char *);
  void bridge_void(const char *);
  void report(int, unsigned, const char *);
  void statistics();
};
std::shared_ptr<Host> lookup(uint64_t);
std::shared_ptr<Host> active_host();
void set_active(const std::shared_ptr<Host> &);
void clear_active(uint64_t);
Json unavailable_capabilities();
void configure(Host &);
std::string certificate_fingerprint(const std::filesystem::path &);
void arm_pairing(Host &, const Json &);
void cancel_pairing(Host &, const Json *);
void input_event(int kind, double x = 0, double y = 0, int action = 0, std::string_view text = {},
  uint32_t pointer_id = 0, int key_code = 0, int modifiers = 0, int flags = 0, double pressure = 1);
bool supported_mode(const Host &host, int width, int height, int fps);
bool supported_codec_mode(const Host &host, std::string_view codec, int width, int height, int fps);
std::string codec_for_format(int format);
int format_for_codec(std::string_view codec);
}
