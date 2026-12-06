// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "oreach_media_v1.h"
#include <nlohmann/json.hpp>
#include <chrono>
#include <map>
#include <memory>
#include <mutex>
#include <string>
namespace stream { struct session_t; }
namespace rtsp_stream {
struct launch_session_t;
void android_drain_stream(uint64_t serial);
}
namespace video { struct config_t; }
namespace audio { struct config_t; }
namespace oreach::android_host {
struct Host;
/** 同一个Host内的流身份；stream_mutex保护，不拥有Projection或route。 */
struct StreamLedger {
  uint64_t revision=1, next_serial=1, serial=0, joined_serial=0, from_config_revision=0;
  const stream::session_t *session=nullptr;
  bool initialized=false, normal_end=false, stop_expected=false, joined=false, configured=false;
  std::string process_instance, client_id, client_cert, phase="stable";
  nlohmann::json transaction, options, initial_options;
  int rtsp_budget=0, audio_budget=0;
  std::chrono::steady_clock::time_point deadline{};
  std::map<std::string,std::pair<nlohmann::json,nlohmann::json>> replies;
};
/** 与Host::interrupt共用短锁，拒绝停止之后才到达的session start。 */
class StreamStartGuard {
 public:
  explicit StreamStartGuard(const stream::session_t *);
  explicit operator bool() const { return allowed_; }
 private:
  std::shared_ptr<Host> owner_;
  std::unique_lock<std::mutex> lock_;
  bool allowed_=false;
};
void initialize_stream(Host &);
bool stream_launch(Host &, const rtsp_stream::launch_session_t &);
bool stream_can_configure(const Host &);
std::string stream_configuration_permit(const Host &);
bool accept_stream_v2(const video::config_t &,const audio::config_t &,
  const rtsp_stream::launch_session_t &,int64_t budget,int packet_size);
void stream_allocated(const stream::session_t *,const rtsp_stream::launch_session_t &);
uint64_t stream_serial(const stream::session_t *);
void stream_disconnected(const stream::session_t *);
void stream_stopping(const stream::session_t *);
void stream_joined(const stream::session_t *);
void stream_slot_removed(uint64_t);
void stream_failed(const stream::session_t *);
void stream_release_input();
void stream_watchdog();
/** 仅RTSP owner的显式drain调用可设置此线程局部标记。 */
struct ControlledStreamStop {
  explicit ControlledStreamStop(const stream::session_t *);
  ~ControlledStreamStop();
};
nlohmann::json stream_command(Host &,const nlohmann::json &);
}
extern "C" __attribute__((visibility("default"))) int32_t oreach_android_host_stream_command_v2(
  uint64_t,const oreach_media_bytes_v1 *,oreach_media_buffer_v1 *,oreach_media_error_v1 *);
