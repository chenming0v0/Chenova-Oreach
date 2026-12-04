// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include <cstring>
#include <openssl/crypto.h>
namespace oreach::android_host {
void require(bool ok, int code, unsigned stage, const char *detail) {
  if (!ok) throw Failure(code, stage, detail);
}
void keys(const Json &j, std::initializer_list<const char *> names) {
  require(j.is_object() && j.size() == names.size(), OREACH_MEDIA_INVALID_INPUT, 1, "JSON object fields do not match v1");
  for (auto name : names) require(j.contains(name), OREACH_MEDIA_INVALID_INPUT, 1, "Missing required field");
}
Json parse(const oreach_media_bytes_v1 *bytes) {
  require(valid(bytes) && bytes->data && bytes->len && bytes->len <= 65536, -2, 1, "Invalid JSON buffer");
  auto value = Json::parse(bytes->data, bytes->data + bytes->len);
  require(value.is_object() && value.at("schema_version") == 1, -2, 1, "Unsupported JSON schema");
  return value;
}
int output(const std::string &s, oreach_media_buffer_v1 *out) {
  require(valid(out), -2, 1, "Invalid output header");
  out->written = s.size();
  if (out->capacity < s.size() || (!out->data && !s.empty())) return -1;
  if (!s.empty()) std::memcpy(out->data, s.data(), s.size());
  return 0;
}
int failure(oreach_media_error_v1 *e, int c, unsigned stage, const char *message) noexcept {
  if (valid(e)) {
    e->code = c; e->stage = stage; e->upstream_code = 0; e->has_upstream_code = 0;
    if (valid(&e->detail)) {
      size_t n = c == 0 ? 0 : std::min<size_t>(std::strlen(message), 512);
      e->detail.written = n;
      if (e->detail.data && e->detail.capacity >= n && n) std::memcpy(e->detail.data, message, n);
    }
  }
  return c;
}
Json error_json(int c, unsigned s, std::string detail) {
  static const char *codes[] = {"invalid_input", "unsupported", "busy", "unauthorized", "stale_generation", "stale_handle", "invalid_state", "permission_denied", "permission_required", "capture_unavailable", "decoder_unavailable", "audio_unavailable", "port_in_use", "mtu_unsupported", "pairing_failed", "pairing_cancelled", "pairing_ambiguous", "certificate_changed", "app_not_found", "timeout", "cancelled", "transport_closed", "queue_full", "native_failure", "io", "internal"};
  static const char *stages[] = {"request", "authorization", "permission", "host_prepare", "route", "pairing", "app_list", "launch", "negotiation", "decode", "present", "audio", "input", "stop", "registry"};
  return {{"code", c <= -2 && c >= -27 ? codes[-c-2] : "native_failure"},
    {"stage", s >= 1 && s <= 15 ? stages[s-1] : "host_prepare"}, {"detail", detail.substr(0,512)}, {"retryable", true}, {"upstream_code", nullptr}};
}
Env::Env(JavaVM *vm) : vm_(vm) {
  require(vm, -8, 15, "No capture JavaVM");
  int status = vm_->GetEnv(reinterpret_cast<void **>(&env_), JNI_VERSION_1_6);
  if (status == JNI_EDETACHED) {
    require(vm_->AttachCurrentThread(&env_, nullptr) == JNI_OK, -25, 15, "AttachCurrentThread failed"); attached_ = true;
  } else require(status == JNI_OK, -25, 15, "GetEnv failed");
}
Env::~Env() { if (attached_) vm_->DetachCurrentThread(); }
void Env::check() const {
  if (env_->ExceptionCheck()) { env_->ExceptionClear(); throw Failure(-25, 4, "Android platform bridge failed"); }
}
PairAttempt::~PairAttempt() { if (!pin.empty()) OPENSSL_cleanse(pin.data(), pin.size()); }
jmethodID Host::method(JNIEnv *env, const char *name, const char *sig) {
  auto cls = env->GetObjectClass(bridge);
  auto id = cls ? env->GetMethodID(cls, name, sig) : nullptr;
  if (cls) env->DeleteLocalRef(cls);
  if (env->ExceptionCheck()) env->ExceptionClear();
  require(id, -25, 15, "Capture bridge method missing"); return id;
}
void Host::bridge_void(const char *name) {
  if (!bridge) return;
  Env env(vm); env->CallVoidMethod(bridge, method(env.get(),name,"()V")); env.check();
}
bool Host::authorized() {
  if (!bridge || interrupted) return false;
  Env env(vm); auto result = env->CallBooleanMethod(bridge,method(env.get(),"isAuthorized","()Z")); env.check(); return result;
}
void Host::emit(unsigned kind, int status, const Json *payload) {
  auto data = payload ? payload->dump() : std::string{};
  oreach_media_event_v1 event{}; event.abi_version=1; event.struct_size=sizeof(event);
  event.context=context; event.kind=kind; event.status=status;
  event.payload={1,sizeof(oreach_media_bytes_v1),reinterpret_cast<const uint8_t *>(data.data()),data.size()};
  events.on_event(events.userdata,&event);
}
void Host::report(int code, unsigned stage, const char *detail) {
  Json j={{"schema_version",1},{"error",error_json(code,stage,detail)}}; emit(OREACH_MEDIA_EVENT_ERROR,code,&j);
}
void Host::statistics() {
  Json stats={{"frames_received",0},{"frames_decoded",0},{"frames_presented",0},
    {"last_presented_pts_us",nullptr},{"last_presented_monotonic_us",nullptr},
    {"audio_packets_received",0},{"audio_frames_decoded",0},{"audio_frames_played",0},
    {"audio_frames_captured",audio_frames.load()},{"video_packets_dropped",0},{"oversize_datagrams",0},
    {"video_queue_age_us",0},{"decoder_name",nullptr},
    {"encoder_name",capabilities.at("codecs").at(0).at("implementation")},
    {"audio_source",request.at("options").at("audio")=="stereo" ? "system_playback" : "none"}};
  emit(OREACH_MEDIA_EVENT_STATISTICS,0,&stats);
}
Json unavailable_capabilities() {
  Json input;
  for (auto key : {"relative_mouse","absolute_mouse","mouse_buttons","scroll","raw_keyboard","text","touch","tap","drag","global_back","global_home"}) input[key]=false;
  input["requires_accessibility"]=true;
  return {{"compiled",true},{"available",false},{"reason",error_json(-10,3,"A new MediaProjection consent and capture binding are required")},
    {"permissions",Json::array({{{"name","media_projection"},{"state","required"}},{{"name","accessibility"},{"state","required"}}})},
    {"max_sessions",1},{"codecs",Json::array()},{"input",input},
    {"audio",{{"playback",false},{"system_capture",false},{"modes",Json::array({"muted"})},{"sample_rates",Json::array()}}},{"displays",Json::array()}};
}
}
