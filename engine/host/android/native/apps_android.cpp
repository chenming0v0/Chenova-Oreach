// SPDX-License-Identifier: AGPL-3.0-only
#include "apps_android.h"
#include "media_android.h"
#include "rtsp.h"
#include "video.h"
#include "audio.h"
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
bool prepare_display(const rtsp_stream::launch_session_t &s) {
  auto h=active_host();if(!h||!h->ready||!h->authorized())return false;
  return s.width==1280&&s.height==720&&s.fps==30&&!s.enable_hdr&&(s.surround_info&0xffff)==2;
}
bool accept_stream(const video::config_t &v,const audio::config_t &a) {
  auto h=active_host();return h&&h->ready&&h->authorized()&&v.width==1280&&v.height==720&&v.framerate==30&&
    v.videoFormat==video::format_h264&&v.encoderCscMode==2&&v.enableIntraRefresh==0&&v.dynamicRange==0&&v.chromaSamplingType==0&&a.channels==2&&
    !a.flags[audio::config_t::CUSTOM_SURROUND_PARAMS]&&(a.packetDuration==5||a.packetDuration==10||a.packetDuration==20);
}
void revert_display(){
  // Android 不修改系统显示配置。失败的 launch 仍须验证授权，失效则统一停止。
  if(auto h=active_host();h&&!h->interrupted&&!h->authorized())h->stop_request("capture_revoked");
}
}
