// SPDX-License-Identifier: AGPL-3.0-only
#include "stream_change.h"
#include "media_android.h"
#include "apps_android.h"
#include "rtsp.h"
#include "stream.h"
#include "config.h"
#include "video.h"
#include "audio.h"
#include <openssl/rand.h>
#include <android/log.h>
#include <cmath>
using namespace std::chrono_literals;
namespace oreach::android_host {
namespace {
thread_local const stream::session_t *controlled_stop=nullptr;
std::string random_id() {
  unsigned char bytes[16]; require(RAND_bytes(bytes,sizeof(bytes))==1,-25,9,"Stream identity unavailable");
  static constexpr char hex[]="0123456789abcdef";
  std::string result; for(auto b:bytes){result+=hex[b>>4];result+=hex[b&15];}return result;
}
bool hex_id(const Json &v) {
  if(!v.is_string())return false;
  const auto &s=v.get_ref<const std::string &>();
  return s.size()==32 && s.find_first_not_of("0123456789abcdef")==std::string::npos;
}
bool window(const StreamLedger &s) {
  return !s.transaction.is_null() && std::chrono::steady_clock::now()<s.deadline &&
    (s.phase=="prepared" || s.phase=="draining" || s.phase=="joined_and_armed" || s.phase=="starting");
}
void trace(Host &h,const char *event,uint64_t serial) {
  Json value={{"event",event},{"media_id",h.context.media_id},{"generation",h.context.generation},
    {"process_instance",h.stream.process_instance},{"session_serial",serial},{"stream_revision",h.stream.revision}};
  if(!h.stream.transaction.is_null()) {
    value["permit_id"]=h.stream.transaction.at("permit_id");
    value["request_id"]=h.stream.transaction.at("request_id");
  }
  __android_log_print(ANDROID_LOG_INFO,"OreachStreamTrace","%s",value.dump().c_str());
}
Json bridge_observation(Host &h) {
  Env env(h.vm);
  auto result=static_cast<jstring>(env->CallObjectMethod(h.bridge,h.method(env.get(),"streamObservation","()Ljava/lang/String;")));
  env.check();require(result,-11,9,"No encoder observation");
  auto text=env->GetStringUTFChars(result,nullptr);require(text,-25,9,"No encoder observation text");
  std::string data(text);env->ReleaseStringUTFChars(result,text);env->DeleteLocalRef(result);
  return Json::parse(data);
}
Json positive(const Json &j,const char *name) {
  auto v=j.value(name,Json());
  if(v.is_number_unsigned() && v.get<uint64_t>()>0)return v;
  if(v.is_number_integer() && v.get<int64_t>()>0)return v;
  // MediaFormat可能返回float，只有精确整数才适合本合同的目标参数。
  if(v.is_number_float()) { double x=v.get<double>();if(x>0 && x<=500000000 && std::floor(x)==x)return uint64_t(x); }
  return nullptr;
}
Json response(const Json &q,const StreamLedger &s,const char *status,Json observation=nullptr) {
  return {{"schema","oreach.host-stream.local"},{"version",2},{"kind",q.at("kind")},
    {"request_id",q.value("request_id",Json())},{"permit_id",q.value("permit_id",Json())},
    {"session_serial",s.serial},{"status",status},{"error",nullptr},{"observation",std::move(observation)}};
}
void context(Host &h,const Json &q) {
  require(q.at("schema")=="oreach.host-stream.local" && q.at("version")==2,-2,9,"Invalid stream command version");
  require(q.at("session_id")==h.request.at("context").at("session_id") &&
    q.at("generation")==h.context.generation && q.at("wire_media_id")==h.context.wire_media_id,-6,9,"Foreign stream context");
  require(h.ready && !h.interrupted,-22,9,"Capture stopped");
}
void validate_options(Host &h,const Json &o) {
  keys(o,{"width","height","fps","bitrate_kbps","codec","bit_depth","hdr","audio","packet_size"});
  int fps=o.at("fps").get<int>();
  const auto codec=o.at("codec").get<std::string>();
  require(supported_codec_mode(h, codec, o.at("width").get<int>(), o.at("height").get<int>(), fps) &&
    codec==h.accepted_stream.codec && o.at("bit_depth")==8 && o.at("hdr")==false &&
    o.at("audio")==h.request.at("options").at("audio") &&
    o.at("bitrate_kbps").get<int>()>=2000 && o.at("bitrate_kbps").get<int>()<=500000,-3,9,"Unsupported stream options");
  require(!h.stream.initial_options.is_null() && o.at("packet_size")==h.stream.initial_options.at("packet_size"),-3,9,"Packet size cannot change");
}
void same_transaction(const StreamLedger &s,const Json &q) {
  require(!s.transaction.is_null(),-8,9,"No stream transaction");
  for(auto name:{"session_id","generation","wire_media_id","request_id","from_stream_revision","to_stream_revision","permit_id","old_session_serial"})
    require(s.transaction.at(name)==q.at(name),-6,9,"Stale stream transaction");
}
}
ControlledStreamStop::ControlledStreamStop(const stream::session_t *s){controlled_stop=s;}
ControlledStreamStop::~ControlledStreamStop(){controlled_stop=nullptr;}
StreamStartGuard::StreamStartGuard(const stream::session_t *session):owner_(active_host()) {
  if(!owner_)return;
  lock_=std::unique_lock(owner_->stream_mutex);
  try { allowed_=!owner_->interrupted && owner_->ready && owner_->stream.session==session && owner_->authorized(); }
  catch(...) { allowed_=false; }
}
void initialize_stream(Host &h) {
  std::lock_guard lock(h.stream_mutex);
  require(!h.stream.initialized,-8,9,"Stream ledger already initialized");
  h.stream.initialized=true;h.stream.process_instance=random_id();
}
bool stream_can_configure(const Host &h) {
  const auto &s=h.stream;
  return !h.stream_accepted || (window(s) && s.phase=="joined_and_armed" && s.joined && !s.session && !s.configured);
}
std::string stream_configuration_permit(const Host &h) {
  return h.stream_accepted?h.stream.transaction.at("permit_id").get<std::string>():std::string{};
}
bool stream_launch(Host &h,const rtsp_stream::launch_session_t &launch) {
  if(!stream_can_configure(h) || launch.unique_id.empty() || launch.client_cert.empty())return false;
  auto &s=h.stream;
  if(s.client_id.empty()) {s.client_id=launch.unique_id;s.client_cert=launch.client_cert;}
  if(s.client_id!=launch.unique_id || s.client_cert!=launch.client_cert)return false;
  if(launch.appid!=screen_app_id && !(launch.appid==0 && apps.running()==screen_app_id))return false;
  if(h.stream_accepted) {
    const auto &o=s.options;
    if(o.at("width")!=launch.width || o.at("height")!=launch.height || o.at("fps")!=launch.fps)return false;
  }
  return true;
}
bool accept_stream_v2(const video::config_t &v,const audio::config_t &a,
    const rtsp_stream::launch_session_t &launch,int64_t budget,int packet_size) {
  auto h=active_host();if(!h)return false;
  {
    std::lock_guard lock(h->stream_mutex);
    if(!stream_launch(*h,launch) || budget<2000 || budget>500000)return false;
    if(h->stream_accepted && (h->stream.options.at("bitrate_kbps")!=budget ||
        h->stream.options.at("packet_size")!=packet_size))return false;
    h->stream.rtsp_budget=budget;
    h->stream.audio_budget=(a.flags[audio::config_t::HIGH_QUALITY] ? 256 : 96) * a.channels;
    if(h->stream.initial_options.is_null())h->stream.initial_options={{"packet_size",packet_size}};
  }
  return accept_stream(v,a);
}
void stream_allocated(const stream::session_t *session,const rtsp_stream::launch_session_t &launch) {
  auto h=active_host();require(bool(h),-8,9,"No capture owner");
  std::lock_guard lock(h->stream_mutex);auto &s=h->stream;
  require(!h->interrupted && h->stream_accepted && !s.session && s.configured &&
    s.client_id==launch.unique_id && s.client_cert==launch.client_cert,-8,9,"Allocation lacks accepted stream permit");
  if(!s.transaction.is_null()) {
    require(window(s) && s.phase=="joined_and_armed" && s.joined,-8,9,"Old stream has not joined");
    s.revision=s.transaction.at("to_stream_revision").get<uint64_t>();s.phase="starting";
  }
  s.serial=s.next_serial++;s.session=session;s.normal_end=false;s.stop_expected=false;s.joined=false;
  trace(*h,"stream_allocated",s.serial);
}
uint64_t stream_serial(const stream::session_t *session) {
  auto h=active_host();if(!h)return 0;
  std::lock_guard lock(h->stream_mutex);return h->stream.session==session?h->stream.serial:0;
}
void stream_disconnected(const stream::session_t *session) {
  auto h=active_host();if(!h)return;
  std::lock_guard lock(h->stream_mutex);auto &s=h->stream;
  if(s.session==session)s.normal_end=true;
}
void stream_stopping(const stream::session_t *session) {
  auto h=active_host();if(!h)return;
  bool expected=false;
  {
    std::lock_guard lock(h->stream_mutex);auto &s=h->stream;
    expected=s.session==session && window(s) && s.transaction.at("old_session_serial")==s.serial &&
      (s.normal_end || controlled_stop==session);
    if(s.session==session)s.stop_expected=expected;
  }
  if(!expected && !h->interrupted)h->stop_request("peer_closed");
}
void stream_joined(const stream::session_t *session) {
  auto h=active_host();if(!h)return;
  bool expected=false;
  {
    std::lock_guard lock(h->stream_mutex);auto &s=h->stream;
    expected=s.session==session && s.stop_expected && window(s) && s.transaction.at("old_session_serial")==s.serial;
    if(s.session==session){s.joined=true;trace(*h,"stream_threads_joined",s.serial);}
  }
  if(!expected && !h->interrupted)h->stop_request("peer_closed");
}
void stream_slot_removed(uint64_t serial) {
  auto h=active_host();if(!h)return;
  std::lock_guard lock(h->stream_mutex);auto &s=h->stream;
  if(serial!=0 && serial==s.serial && s.joined) {
    s.session=nullptr;s.joined_serial=serial;
    trace(*h,"stream_slot_removed",serial);h->wake.notify_all();
  }
}
void stream_failed(const stream::session_t *) {if(auto h=active_host())h->stop_request("failed");}
void stream_release_input() {
  if(auto h=active_host();h && h->bridge) {
    try { h->bridge_void("releaseInput"); }
    catch(...) { h->report(-25,13,"Stream input release did not complete");h->stop_request("failed"); }
  }
}
void stream_watchdog() {
  auto h=active_host();if(!h||h->interrupted)return;
  bool stop=false;
  {
    std::lock_guard lock(h->stream_mutex);auto &s=h->stream;
    if(s.transaction.is_null() || s.phase=="stable" || s.phase=="finished" || s.phase=="aborted" ||
        std::chrono::steady_clock::now()<s.deadline)return;
    if(s.phase=="prepared" && s.session && !s.normal_end && !s.joined && !s.stop_expected)s.phase="aborted";
    else stop=true;
  }
  if(stop)h->stop_request("failed");
}
Json stream_command(Host &h,const Json &q) {
  const auto kind=q.at("kind").get<std::string>();
  if(kind=="initialize") {
    keys(q,{"schema","version","kind","session_id","generation","wire_media_id","stream_revision"});
    context(h,q);require(q.at("stream_revision")==1,-2,9,"Invalid initial revision");
    std::lock_guard lock(h.stream_mutex);require(h.stream.initialized,-8,9,"Missing initial stream ledger");
    return response(q,h.stream,"pending");
  }
  if (kind == "set_bitrate") {
    keys(q,{"schema","version","kind","session_id","generation","wire_media_id","request_id","stream_revision","budget_kbps"});
    context(h,q);
    require(h.authorized() && hex_id(q.at("request_id")),-5,9,"Invalid live bitrate owner");
    std::unique_lock lock(h.stream_mutex);
    auto &s = h.stream;
    require(s.session && h.stream_accepted && !s.joined && !s.normal_end && s.revision == q.at("stream_revision") &&
      (s.phase == "stable" || s.phase == "finished" || s.phase == "aborted"),-8,9,"Stream is not stable");
    const int budget = q.at("budget_kbps").get<int>();
    require(budget >= 2000 && budget <= 500000,-2,9,"Bitrate outside network budget");
    // 与 RTSP 启动协商保持相同的 FEC、音频和包头预算。
    int target = budget;
    if (config::stream.fec_percentage <= 80) target /= 100.f / (100 - config::stream.fec_percentage);
    target -= std::min(s.audio_budget, target / 5);
    target -= std::min(500, target / 10);
    const auto serial = s.serial;
    const auto protection = stream::video_protection(*s.session);
    lock.unlock();
    Env env(h.vm);
    const int accepted = protection->manual(target, [&](int kbps) {
      env->CallVoidMethod(h.bridge, h.method(env.get(), "setBitrate", "(I)V"), static_cast<jint>(kbps * 1000));
      env.check();
      return kbps;
    });
    lock.lock();
    require(!h.interrupted && s.serial == serial && s.session && !s.normal_end && !s.joined,-8,9,"Stream ended during bitrate change");
    s.rtsp_budget = budget;
    h.accepted_stream.encoder_bitrate_kbps = accepted;
    return response(q,s,"applied",{{"encoder_kbps",accepted}});
  }
  require(kind=="arm"||kind=="drain_arm"||kind=="abort"||kind=="finish"||kind=="query",-2,9,"Unknown stream command");
  if(kind=="arm")keys(q,{"schema","version","kind","session_id","generation","wire_media_id","request_id","from_stream_revision","to_stream_revision","permit_id","old_session_serial","options"});
  else keys(q,{"schema","version","kind","session_id","generation","wire_media_id","request_id","from_stream_revision","to_stream_revision","permit_id","old_session_serial"});
  context(h,q);require(h.authorized(),-5,9,"Capture authorization revoked");
  require(hex_id(q.at("request_id"))&&hex_id(q.at("permit_id")),-2,9,"Invalid stream request identity");
  const auto cache=q.at("request_id").get<std::string>()+"/"+kind;
  std::unique_lock lock(h.stream_mutex);auto &s=h.stream;
  if(kind!="query")if(auto it=s.replies.find(cache);it!=s.replies.end()) {
    require(it->second.first==q,-2,9,"Conflicting stream command retry");return it->second.second;
  }
  auto save=[&](Json value){s.replies.emplace(cache,std::make_pair(q,value));return value;};
  if(kind=="arm") {
    require(s.phase=="stable"||s.phase=="finished"||s.phase=="aborted",-4,9,"Stream change already pending");
    require(s.session && !s.joined && !s.normal_end && h.stream_accepted && !h.stream_configuring &&
      q.at("old_session_serial")==s.serial && q.at("from_stream_revision")==s.revision &&
      q.at("to_stream_revision").is_number_unsigned() && q.at("to_stream_revision").get<uint64_t>()>s.revision,-6,9,"Stale stream revision");
    require(s.replies.size()<1024,-4,9,"Stream attempt limit reached");validate_options(h,q.at("options"));
    s.transaction=q;s.options=q.at("options");s.from_config_revision=h.accepted_stream.revision;
    s.deadline=std::chrono::steady_clock::now()+20s;s.phase="prepared";s.configured=false;
    trace(h,"stream_prepared",s.serial);return save(response(q,s,"prepared"));
  }
  same_transaction(s,q);
  if(kind=="abort") {
    bool usable=(s.phase=="prepared"||s.phase=="aborted") && s.session && !s.normal_end && !s.joined && !s.stop_expected;
    if(usable){s.phase="aborted";return save(response(q,s,"aborted"));}
    lock.unlock();h.stop_request("failed");throw Failure(-8,9,"Old stream already drained");
  }
  require(window(s) || s.phase=="finished",-21,9,"Stream permit expired");
  if(kind=="drain_arm") {
    require(s.phase=="prepared",-8,9,"Stream permit is not prepared");
    s.phase="draining";s.deadline=std::chrono::steady_clock::now()+40s;
    const auto serial=q.at("old_session_serial").get<uint64_t>();
    lock.unlock();rtsp_stream::android_drain_stream(serial);lock.lock();
    bool done=h.wake.wait_for(lock,10s,[&]{return h.interrupted || (s.joined_serial==serial && s.session==nullptr);});
    if(!done || h.interrupted || !s.joined || !s.stop_expected) {
      lock.unlock();h.stop_request("failed");throw Failure(-21,14,"Old host session did not join");
    }
    const auto revision=s.from_config_revision;lock.unlock();
    require(h.authorized(),-5,9,"Capture revoked after join");
    Env env(h.vm);auto permit=env->NewStringUTF(q.at("permit_id").get_ref<const std::string &>().c_str());
    require(permit,-25,9,"Permit allocation failed");
    bool armed=env->CallBooleanMethod(h.bridge,h.method(env.get(),"armStreamChange","(Ljava/lang/String;J)Z"),permit,static_cast<jlong>(revision));
    env->DeleteLocalRef(permit);env.check();require(armed && h.authorized(),-11,9,"Capture reconfigure permit rejected");
    lock.lock();require(!h.interrupted,-22,9,"Stopped before reconfigure arm");
    h.pending_stream={};s.phase="joined_and_armed";trace(h,"stream_joined_and_armed",serial);
    return save(response(q,s,"joined_and_armed"));
  }
  if(kind=="finish") {
    require(s.phase=="starting" && s.session && !s.joined && !s.normal_end && s.serial!=q.at("old_session_serial").get<uint64_t>(),-8,9,"New stream is not alive");
    s.phase="finished";trace(h,"stream_finished",s.serial);return save(response(q,s,"finished"));
  }
  if((s.phase!="starting" && s.phase!="finished") || !s.session || s.joined || s.normal_end)return response(q,s,"pending");
  const auto serial=s.serial, revision=h.accepted_stream.revision;
  const auto accepted=h.accepted_stream;const int budget=s.rtsp_budget;lock.unlock();
  const auto actual=bridge_observation(h);require(h.authorized(),-5,9,"Capture revoked while observing");lock.lock();
  if(h.interrupted || !s.session || s.serial!=serial || s.joined || s.normal_end ||
    !actual.value("configured",false) || !actual.value("stream_accepted",false) ||
    actual.at("config_revision")!=revision || revision<=s.from_config_revision)return response(q,s,"pending");
  // The v2 wire receipt has no codec field. Prove format identity here before emitting it.
  require(s.options.at("codec")==accepted.codec && actual.value("codec",std::string{})==accepted.codec,-11,9,"Encoder output codec mismatch");
  const auto expected_mime=accepted.codec=="hevc"?"video/hevc":accepted.codec=="av1"?"video/av01":"video/avc";
  if(!actual.contains("output_mime")||actual.at("output_mime").is_null())return response(q,s,"pending");
  require(actual.at("output_mime")==expected_mime,-11,9,"Encoder output MIME mismatch");
  auto fps=positive(actual,"output_frame-rate");
  Json host={{"source","mediacodec_output_format"},{"process_instance",s.process_instance},{"session_serial",serial},
    {"config_revision",revision},{"probe_round",nullptr},{"encoder",actual.at("encoder_name")},{"backend",actual.at("encoder_name")},
    {"rtsp_budget_kbps",budget},{"rtsp_encoder_bitrate_kbps",accepted.encoder_bitrate_kbps},
    {"accepted",{{"width",accepted.width},{"height",accepted.height},{"fps",accepted.fps},{"encoder_bitrate_bps",uint64_t(accepted.encoder_bitrate_kbps)*1000}}},
    {"actual",{{"width",positive(actual,"output_width")},{"height",positive(actual,"output_height")},
      {"fps_num",fps},{"fps_den",fps.is_null()?Json():Json(1)},{"encoder_bitrate_bps",positive(actual,"output_bitrate")}}},
    {"first_idr_pts_us",actual.value("first_idr_pts_us",Json())}};
  return response(q,s,"pending",std::move(host));
}
}
extern "C" int32_t oreach_android_host_stream_command_v2(uint64_t handle,const oreach_media_bytes_v1 *request,
    oreach_media_buffer_v1 *out,oreach_media_error_v1 *error) {
  using namespace oreach::android_host;
  try {
    require(valid(out) && (out->capacity==0 || out->data),-2,9,"Invalid stream output buffer");
    // v1 parse只接受schema_version=1；私有命令使用独立schema/version。
    require(valid(request) && request->data && request->len>0 && request->len<=65536,-2,9,"Invalid stream command buffer");
    auto q=Json::parse(request->data,request->data+request->len);
    require(q.is_object(),-2,9,"Stream command must be an object");
    auto h=lookup(handle);std::lock_guard control(h->control);
    auto result=stream_command(*h,q);auto rc=output(result.dump(),out);
    return failure(error,rc,9,rc==-1?"Buffer too small":"");
  }catch(const Failure &e){return failure(error,e.code,e.stage,e.what());}
   catch(const nlohmann::json::exception &){return failure(error,-2,9,"Invalid stream command JSON");}
   catch(...){return failure(error,-25,9,"Android stream command failed");}
}
