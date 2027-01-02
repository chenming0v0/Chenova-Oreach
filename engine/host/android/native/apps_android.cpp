// SPDX-License-Identifier: AGPL-3.0-only
#include "apps_android.h"
#include "media_android.h"
#include "rtsp.h"
#include "video.h"
#include "audio.h"
#include <android/log.h>
namespace oreach::android_host {
AndroidApps apps;
int AndroidApps::execute(int id,std::shared_ptr<rtsp_stream::launch_session_t> session) {
  if(id!=screen_app_id)return 404;
  if(!session||!prepare_display(*session))return 503;
  bool expected=false;return active_.compare_exchange_strong(expected,true)?0:409;
}
int AndroidApps::running() const {return active_?screen_app_id:0;}
const std::vector<ScreenApp> &AndroidApps::get_apps() const {return apps_;}
std::string AndroidApps::get_app_image(int id) const {
  auto h=active_host();return h&&id==screen_app_id?(h->state_dir/"screen.png").string():std::string{};
}
std::string AndroidApps::get_last_run_app_name() const {return "Android Screen";}
void AndroidApps::terminate(){active_=false;if(auto h=active_host())h->stop_request("peer_closed");}
void AndroidApps::reset(){active_=false;}
void refresh_apps(const std::string &){/* 应用列表是不可变的单一 Android Screen，不读取桌面命令配置。 */}
std::string codec_for_format(int format) {
  if(format==video::format_h264)return "h264";
  if(format==video::format_hevc)return "hevc";
  if(format==video::format_av1)return "av1";
  return {};
}
bool supported_codec_mode(const Host &host,std::string_view selected,int width,int height,int fps) {
  if(width<=0||height<=0||width>8192||height>8192||(fps!=30&&fps!=60&&fps!=90&&fps!=120&&fps!=144))return false;
  for(const auto &cap:host.capabilities.at("codecs")) {
    if(cap.value("codec",std::string{})!=selected||cap.value("hdr",true))continue;
    const int w=cap.value("max_width",0),h=cap.value("max_height",0),rate=cap.value("max_fps",0);
    if(selected=="h264"&&width==w&&height==h&&fps<=rate)return true;
    if(selected=="hevc"||selected=="av1") {
      const auto depths=cap.value("bit_depths",Json::array());
      if(cap.value("hardware",false)&&depths==Json::array({8})&&width==w&&height==h&&fps==rate)return true;
    }
  }
  return false;
}
bool supported_mode(const Host &host,int width,int height,int fps) {
  for(const auto name:{std::string_view{"av1"},std::string_view{"hevc"},std::string_view{"h264"}})
    if(supported_codec_mode(host,name,width,height,fps))return true;
  return false;
}
namespace {
bool same_mode(const StreamConfiguration &value,int width,int height,int fps) {
  return value.width==width&&value.height==height&&value.fps==fps;
}
}
bool prepare_display(const rtsp_stream::launch_session_t &s) {
  auto h=active_host();if(!h||!h->ready||!h->authorized()||rtsp_stream::session_count()!=0)return false;
  if(s.enable_hdr||(s.surround_info&0xffff)!=2||!s.surround_params.empty()||!supported_mode(*h,s.width,s.height,s.fps))return false;
  std::lock_guard lock(h->stream_mutex);
  if(h->interrupted||h->stream_configuring||!stream_can_configure(*h))return false;
  if(!stream_launch(*h,s))return false;
  // launch/resume 和 AndroidApps::execute 共用此幂等验证，不创建任何媒体资源。
  if(h->pending_stream.width!=0&&!same_mode(h->pending_stream,s.width,s.height,s.fps))return false;
  h->pending_stream={s.width,s.height,s.fps,0,0};
  ++h->prepare_display_calls;
  return true;
}
bool accept_stream(const video::config_t &v,const audio::config_t &a) {
  auto h=active_host();if(!h||!h->ready||!h->authorized()||rtsp_stream::session_count()!=0)return false;
  const auto selected_codec=codec_for_format(v.videoFormat);
  if(selected_codec.empty()||v.encoderCscMode!=2||v.enableIntraRefresh!=0||v.dynamicRange!=0||v.chromaSamplingType!=0||
     a.channels!=2||a.flags[audio::config_t::CUSTOM_SURROUND_PARAMS]||(a.packetDuration!=5&&a.packetDuration!=10&&a.packetDuration!=20)||
     v.bitrate<=0||v.bitrate>500000||!supported_codec_mode(*h,selected_codec,v.width,v.height,v.framerate))return false;
  std::string permit;
  {
    std::lock_guard lock(h->stream_mutex);
    if(h->interrupted||h->stream_configuring||!stream_can_configure(*h)||!same_mode(h->pending_stream,v.width,v.height,v.framerate))return false;
    permit=stream_configuration_permit(*h);
    h->stream_configuring=true;
  }
  try {
    // 既有补丁在 FEC/音频/包开销归一后调用，返回之前没有 session alloc/start。
    Env env(h->vm);
    jstring result=nullptr;
    auto codec_arg=env->NewStringUTF(selected_codec.c_str());require(codec_arg,-25,9,"No stream codec string");
    if(permit.empty()) {
      result=static_cast<jstring>(env->CallObjectMethod(h->bridge,h->method(env.get(),"configureStream","(IIIILjava/lang/String;)Ljava/lang/String;"),
        v.width,v.height,v.framerate,v.bitrate,codec_arg));
    } else {
      auto id=env->NewStringUTF(permit.c_str());require(id,-25,9,"No stream permit string");
      result=static_cast<jstring>(env->CallObjectMethod(h->bridge,h->method(env.get(),"configurePreparedStream","(Ljava/lang/String;IIIILjava/lang/String;)Ljava/lang/String;"),
        id,v.width,v.height,v.framerate,v.bitrate,codec_arg));
      env->DeleteLocalRef(id);
    }
    env->DeleteLocalRef(codec_arg);
    env.check();require(result,-11,9,"Capture stream configuration failed");
    auto text=env->GetStringUTFChars(result,nullptr);require(text,-27,9,"No capture stream configuration");
    std::string data(text);env->ReleaseStringUTFChars(result,text);env->DeleteLocalRef(result);
    auto actual=Json::parse(data);
    require(actual.at("configured").get<bool>()&&actual.at("stream_accepted").get<bool>()&&
      actual.at("width")==v.width&&actual.at("height")==v.height&&actual.at("fps")==v.framerate&&
      actual.at("encoder_bitrate_kbps")==v.bitrate&&actual.at("codec")==selected_codec&&actual.at("config_revision").get<uint64_t>()>0,-11,9,"Capture configuration mismatch");
    require(h->authorized(),-22,9,"Capture revoked during configuration");
    std::lock_guard lock(h->stream_mutex);
    require(!h->interrupted,-22,9,"Capture stopped before stream allocation");
    h->accepted_stream={v.width,v.height,v.framerate,v.bitrate,actual.at("config_revision").get<uint64_t>(),selected_codec};
    h->stream_accepted=true;h->stream_configuring=false;h->stream.configured=true;
    // 记录RTSP归一后的真实参数；客户端预算由同轮客户端证据另行保存。
    Json trace={{"event","rtsp_accepted"},{"capture_trace_id",actual.at("capture_trace_id")},
      {"media_id",h->context.media_id},{"generation",h->context.generation},
      {"width",v.width},{"height",v.height},{"fps",v.framerate},{"encoder_bitrate_kbps",v.bitrate},{"codec",selected_codec},
      {"config_revision",h->accepted_stream.revision},{"prepare_display_calls",h->prepare_display_calls},
      {"rtsp_budget_kbps",h->stream.rtsp_budget},{"stream_revision",permit.empty()?Json(1):h->stream.transaction.at("to_stream_revision")},
      {"permit_id",permit.empty()?Json():Json(permit)}};
    __android_log_print(ANDROID_LOG_INFO,"OreachStreamTrace","%s",trace.dump().c_str());
    return true;
  }catch(const Failure &e){h->report(e.code,e.stage,e.what());}
   catch(...){h->report(-11,9,"Capture stream configuration failed");}
  {std::lock_guard lock(h->stream_mutex);h->stream_configuring=false;}
  // Only an explicit successful Java recovery may keep an initial advanced attempt alive.
  // Reconfiguration has already drained a session and remains fail-closed.
  if(permit.empty()&&selected_codec!="h264"&&!h->interrupted) {
    try {
      Env env(h->vm);
      auto result=static_cast<jstring>(env->CallObjectMethod(h->bridge,h->method(env.get(),"streamObservation","()Ljava/lang/String;")));
      env.check();require(result,-11,9,"No recovery observation");
      auto text=env->GetStringUTFChars(result,nullptr);require(text,-25,9,"No recovery observation text");
      std::string data(text);env->ReleaseStringUTFChars(result,text);env->DeleteLocalRef(result);
      const auto state=Json::parse(data);
      if(state.value("h264_recovered",false)&&state.value("configured",false)&&!state.value("stream_accepted",true)&&
          state.value("codec",std::string{})=="h264"&&h->authorized()) {
        std::lock_guard lock(h->stream_mutex);
        if(!h->interrupted&&!h->stream.session) {
          h->stream_accepted=false;h->stream.configured=false;h->accepted_stream={};h->pending_stream={};
          return false;
        }
      }
    } catch(const Failure &e) {h->report(e.code,e.stage,e.what());}
      catch(const std::exception &) {h->report(-11,9,"Invalid capture recovery observation");}
  }
  h->stop_request("failed");
  return false;
}
void revert_display(){
  // Android 不修改系统显示配置。失败的 launch 仍须验证授权，失效则统一停止。
  if(auto h=active_host();h&&!h->interrupted&&!h->authorized())h->stop_request("capture_revoked");
}
}
