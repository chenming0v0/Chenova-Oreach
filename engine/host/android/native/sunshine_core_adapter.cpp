// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "apps_android.h"
#include "config.h"
#include "globals.h"
#include "httpcommon.h"
#include "input.h"
#include "logging.h"
#include "nvhttp.h"
#include "rtsp.h"
#include "video.h"
#include <map>
#include <enet/enet.h>
extern "C" {
#include <rs.h>
}
namespace oreach::android_host {
namespace {
std::mutex registry_mutex;
std::map<uint64_t,std::shared_ptr<Host>> registry;
std::shared_ptr<Host> active;
uint64_t next_handle=1;
void JNICALL signal(JNIEnv *env, jclass, jlong handle, jint kind, jint code, jstring detail) {
  try {
    auto host=lookup(handle);
    const char *value=detail ? env->GetStringUTFChars(detail,nullptr) : nullptr;
    std::string text=value ? value : "Android platform event";
    if (value) env->ReleaseStringUTFChars(detail,value);
    if (kind==OREACH_MEDIA_EVENT_STOP_REQUESTED) host->stop_request(text.c_str());
    else host->report(code,kind==OREACH_MEDIA_STAGE_INPUT ? 13 : 4,text.c_str());
  } catch (...) { /* 已销毁句柄的晚到系统回调不重新激活会话。 */ }
}
void register_events(Host &host) {
  Env env(host.vm);
  auto cls=static_cast<jclass>(env->CallObjectMethod(host.bridge,host.method(env.get(),"eventsType","()Ljava/lang/Class;")));
  env.check(); require(cls,-25,15,"No HostNativeEvents class");
  JNINativeMethod methods[]={{const_cast<char *>("signal"),const_cast<char *>("(JIILjava/lang/String;)V"),reinterpret_cast<void *>(&signal)}};
  auto status=env->RegisterNatives(cls,methods,1); env->DeleteLocalRef(cls);
  require(status==JNI_OK,-25,15,"RegisterNatives failed");
}
}
Host::Host(uint64_t id, oreach_media_events_v1 e) : handle(id), events(e) {}
Host::~Host() = default;
std::shared_ptr<Host> lookup(uint64_t handle) {
  std::lock_guard lock(registry_mutex); auto it=registry.find(handle);
  require(it!=registry.end(),-7,1,"Unknown Android host handle"); return it->second;
}
std::shared_ptr<Host> active_host() { std::lock_guard lock(registry_mutex); return active; }
void set_active(const std::shared_ptr<Host> &h) {
  std::lock_guard lock(registry_mutex); require(!active,-4,4,"One Android host is already active"); active=h; h->runtime_owned=true;
}
void clear_active(uint64_t h) { std::lock_guard lock(registry_mutex); if(active && active->handle==h) active.reset(); }
void Host::stop_request(const char *reason) {
  // 回调只中断并投递事件，由管理线程调用 stop/join。
  interrupt(); if(!stop_notified.exchange(true)) { Json payload=reason; emit(OREACH_MEDIA_EVENT_STOP_REQUESTED,0,&payload); }
}
void Host::interrupt() {
  { std::scoped_lock lock(mutex,stream_mutex); interrupted=true; ready=false; }
  wake.notify_all();
  cancel_pairing(*this,nullptr);
  // mail 与 context 在准备早期即建立，且直到所有回调结束前保留。
  std::lock_guard lock(mutex);
  if (runtime_owned && prepared && mail::man) mail::man->event<bool>(mail::shutdown)->raise(true);
}
void listener_ready(uint16_t port) {
  if(auto h=active_host()) { std::lock_guard lock(h->mutex); h->listeners.insert(port); h->wake.notify_all(); }
}
void session_hang() { if(auto h=active_host()) h->report(-25,14,"Sunshine session join exceeded 10 seconds"); }
void Host::start(const Json &j,const oreach_media_platform_binding_v1 &binding) {
  require(!prepared,-8,4,"Host already prepared");
  keys(j,{"schema_version","context","endpoint","options","private_state_dir"});
  const auto &c=j.at("context"); keys(c,{"media_id","wire_media_id","session_id","generation"});
  context={1,sizeof(context),c.at("media_id").get<uint64_t>(),c.at("wire_media_id").get<uint64_t>(),c.at("generation").get<uint64_t>()};
  require(context.media_id && context.wire_media_id && context.generation && !c.at("session_id").get<std::string>().empty(),-2,1,"Invalid media context");
  require(binding.kind==OREACH_MEDIA_PLATFORM_ANDROID_CAPTURE && !binding.reserved && binding.java_vm && binding.java_global_ref && !binding.native_object,-2,15,"Invalid capture binding");
  {std::lock_guard lock(stream_mutex);pending_stream={};accepted_stream={};stream_configuring=false;stream_accepted=false;prepare_display_calls=0;}
  request=j; state_dir=j.at("private_state_dir").get<std::string>();
  initialize_stream(*this);
  require(state_dir.is_absolute() && !state_dir.empty(),-2,4,"Private state directory must be absolute");
  const auto &o=j.at("options"); keys(o,{"display_id","capture_id","audio","allow_input"});
  require(o.at("capture_id").is_number_unsigned() && o.at("capture_id").get<uint64_t>()>0,-10,3,"CaptureId is required");
  require(o.at("display_id")=="android-default",-11,4,"Only the default Android display is supported");
  require(o.at("audio")=="muted" || o.at("audio")=="stereo",-3,12,"Only stereo playback capture is supported");
  vm=static_cast<JavaVM *>(binding.java_vm); bridge=static_cast<jobject>(binding.java_global_ref);
  {
    std::lock_guard lock(mutex); mail::man=std::make_shared<safe::mail_raw_t>(); prepared=true;
  }
  require(!interrupted,-22,4,"Preparation cancelled");
  configure(*this); log=logging::init(3,config::sunshine.log_file);
  require(http::init()==0,-26,4,"Unable to initialize stable host credentials");
  register_events(*this);
  {
    Env env(vm);
    auto result=static_cast<jstring>(env->CallObjectMethod(bridge,method(env.get(),"prepare","(JJJZZ)Ljava/lang/String;"),
      static_cast<jlong>(handle),static_cast<jlong>(context.media_id),static_cast<jlong>(context.generation),
      static_cast<jboolean>(o.at("audio")=="stereo"),static_cast<jboolean>(o.at("allow_input").get<bool>())));
    env.check(); require(result,-11,4,"Capture preparation failed");
    auto text=env->GetStringUTFChars(result,nullptr); require(text,-27,4,"No capability payload");
    std::string data(text); env->ReleaseStringUTFChars(result,text); env->DeleteLocalRef(result);
    capabilities=Json::parse(data);
  }
  require(capabilities.at("available").get<bool>() && authorized(),-11,4,"Capture or encoder unavailable");
  if(o.at("audio")=="stereo") require(capabilities.at("audio").at("system_capture").get<bool>(),-13,12,"Playback capture permission or device unavailable");
  require(video::probe_encoders()==0,-11,4,"No configured H264 surface encoder");
  task_pool.start(1); pool_started=true; input_guard=input::init();
  // ENet 初始化由固定上游 net::host_create 的 call_once 管理。
  reed_solomon_init();
  require(stream::android_start_broadcast(),-14,4,"Unable to bind GameStream UDP ports"); broadcast_started=true;
  auto run=[this](auto entry) {
    try { entry(); }
    catch(...) { report(-25,4,"Sunshine listener failed"); }
    if(!interrupted) stop_request("failed");
    wake.notify_all();
  };
  http_thread=std::jthread([run]{run(nvhttp::start);});
  rtsp_thread=std::jthread([run]{run(rtsp_stream::start);});
  const auto base=j.at("endpoint").at("base_port").get<uint16_t>();
  {
    std::unique_lock lock(mutex);
    bool signalled=wake.wait_for(lock,std::chrono::seconds(10),[&]{return interrupted || (listeners.contains(base) && listeners.contains(base-5) && listeners.contains(base+21));});
    require(signalled,-21,4,"GameStream listeners did not become ready");
    require(!interrupted,-22,4,"GameStream preparation interrupted");
  }
  auto offer=Json{{"schema_version",1},{"media_id",c.at("wire_media_id")},{"session_id",c.at("session_id")},{"generation",c.at("generation")},
    {"role","host"},{"protocol","gamestream"},{"base_port",base},{"server_certificate_sha256",certificate_fingerprint(config::nvhttp.cert)},
    {"app",{{"app_id",nullptr},{"app_name","Android Screen"}}},{"display",capabilities.at("displays").at(0)},
    {"codecs",capabilities.at("codecs")},{"input",capabilities.at("input")},{"audio",capabilities.at("audio")}};
  snapshot={{"schema_version",1},{"context",c},{"endpoint",j.at("endpoint")},{"offer",offer}};
  { std::lock_guard lock(mutex); require(!interrupted,-22,4,"Preparation cancelled"); ready=true; }
  statistics();
}
void Host::join() {
  interrupt();
  if(!runtime_owned) { stopped=true; return; }
  if(pair_watcher.joinable()) pair_watcher.join();
  // 先终止录屏 drain 的新输入，原生 session 线程在 shutdown 后结束并释放借用对象。
  if(bridge) bridge_void("interrupt");
  if(http_thread.joinable()) http_thread.join();
  if(rtsp_thread.joinable()) rtsp_thread.join();
  if(prepared) rtsp_stream::terminate_sessions();
  if(broadcast_started) { stream::android_stop_broadcast(); broadcast_started=false; }
  if(pool_started) { task_pool.stop(); task_pool.join(); task_pool.android_clear_joined(); pool_started=false; }
  input_guard.reset();
  if(bridge) bridge_void("stopAndJoin");
  if(prepared) { rtsp_stream::android_reset_server(); apps.reset(); }
  {std::lock_guard lock(stream_mutex);pending_stream={};accepted_stream={};stream_configuring=false;stream_accepted=false;prepare_display_calls=0;}
  {std::lock_guard lock(stream_mutex);stream=StreamLedger{};}
  bridge=nullptr; vm=nullptr; ready=false;
  {std::lock_guard lock(mutex); prepared=false; attempt.reset(); used_attempts.clear(); mail::man.reset();}
  log.reset(); runtime_owned=false; stopped=true; clear_active(handle);
}
}
namespace {
template<class F> int call(oreach_media_error_v1 *error,F f) noexcept {
  using namespace oreach::android_host;
  try { auto code=f(); return failure(error,code,1,code==-1 ? "Buffer too small" : ""); }
  catch(const Failure &e){return failure(error,e.code,e.stage,e.what());}
  catch(const nlohmann::json::exception &){return failure(error,-2,1,"Invalid v1 JSON value");}
  catch(...){return failure(error,-25,4,"Android host operation failed");}
}
}
using namespace oreach::android_host;
extern "C" {
int32_t oreach_media_android_host_create_v1(const oreach_media_events_v1 *e,uint64_t *out,oreach_media_error_v1 *err) {
  if(out)*out=0;
  return call(err,[&]{require(valid(e)&&e->on_event&&out,-2,1,"Invalid events or handle output");
    std::lock_guard lock(registry_mutex);auto id=next_handle++;registry.emplace(id,std::make_shared<Host>(id,*e));*out=id;return 0;});
}
int32_t oreach_media_android_host_capabilities_v1(oreach_media_buffer_v1 *out,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=active_host();if(h){std::lock_guard lock(h->mutex);if(h->ready)return output(h->capabilities.dump(),out);}return output(unavailable_capabilities().dump(),out);});
}
int32_t oreach_media_android_host_prepare_v1(uint64_t id,const oreach_media_bytes_v1 *j,const oreach_media_platform_binding_v1 *b,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);std::lock_guard lock(h->control);require(valid(b),-2,15,"Invalid binding header");if(h->stopped){h->interrupted=false;h->stopped=false;h->stop_notified=false;h->listeners.clear();}require(!h->interrupted,-22,4,"Host handle was interrupted");auto req=parse(j);set_active(h);h->start(req,*b);return 0;});
}
int32_t oreach_media_android_host_snapshot_v1(uint64_t id,oreach_media_buffer_v1 *out,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);std::lock_guard lock(h->control);require(h->ready,-8,4,"Host not ready");return output(h->snapshot.dump(),out);});
}
int32_t oreach_media_android_host_arm_pairing_v1(uint64_t id,const oreach_media_bytes_v1 *j,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);std::lock_guard lock(h->control);arm_pairing(*h,parse(j));return 0;});
}
int32_t oreach_media_android_host_submit_pairing_pin_v1(uint64_t id,const oreach_media_bytes_v1 *j,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);std::lock_guard lock(h->control);submit_pin(*h,parse(j));return 0;});
}
int32_t oreach_media_android_host_cancel_pairing_v1(uint64_t id,const oreach_media_bytes_v1 *j,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);auto req=parse(j);cancel_pairing(*h,&req);return 0;});
}
int32_t oreach_media_android_host_interrupt_v1(uint64_t id,oreach_media_error_v1 *err) {
  return call(err,[&]{lookup(id)->interrupt();return 0;});
}
int32_t oreach_media_android_host_stop_v1(uint64_t id,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);h->interrupt();std::lock_guard lock(h->control);h->join();return 0;});
}
int32_t oreach_media_android_host_destroy_v1(uint64_t id,oreach_media_error_v1 *err) {
  return call(err,[&]{auto h=lookup(id);std::lock_guard control(h->control);require(!h->prepared&&!h->bridge&&!h->http_thread.joinable()&&!h->rtsp_thread.joinable(),-4,14,"Host must be stopped before destroy");std::lock_guard lock(registry_mutex);require(!active||active->handle!=id,-4,14,"Host still owns runtime");registry.erase(id);return 0;});
}
}
