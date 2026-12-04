// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "config.h"
#include "file_handler.h"
#include "crypto.h"
#include <openssl/pem.h>
#include <openssl/x509.h>
#include <sys/stat.h>
#include <fstream>
namespace oreach::android_host {
void configure(Host &h) {
  const auto &ep=h.request.at("endpoint");keys(ep,{"schema_version","address","base_port","ports"});
  require(ep.at("schema_version")==1,-2,4,"Invalid endpoint schema");
  auto address=ep.at("address").get<std::string>();auto base=ep.at("base_port").get<int>();
  require((address=="127.0.0.1"||address=="::1")&&base>=6&&base<=65514,-2,4,"Endpoint must be loopback with valid port base");
  const auto &ports=ep.at("ports");keys(ports,{"http","https","rtsp","video","control","audio"});
  const char *names[]={"http","https","rtsp","video","control","audio"};int offsets[]={0,-5,21,9,10,11};
  for(int i=0;i<6;++i)require(ports.at(names[i])==base+offsets[i],-2,4,"GameStream port mapping mismatch");
  std::filesystem::create_directories(h.state_dir);
  require(chmod(h.state_dir.c_str(),0700)==0,-26,4,"Unable to secure private state directory");
  // Android Screen 的应用列表图标，与媒体采集数据无关。
  static const unsigned char icon[]={137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82,0,0,0,1,0,0,0,1,8,4,0,0,0,181,28,12,2,0,0,0,11,73,68,65,84,120,218,99,252,255,31,0,3,3,2,0,239,162,167,91,0,0,0,0,73,69,78,68,174,66,96,130};
  std::ofstream image(h.state_dir/"screen.png",std::ios::binary);
  image.write(reinterpret_cast<const char *>(icon),sizeof(icon));
  require(bool(image),-26,4,"Unable to write Android Screen icon");
  config::sunshine.port=base;config::sunshine.address_family=address=="::1"?"both":"ipv4";config::sunshine.bind_address=address;
  config::sunshine.flags.reset();config::sunshine.system_tray=false;config::sunshine.min_log_level=3;
  config::sunshine.log_file=(h.state_dir/"sunshine.log").string();config::sunshine.config_file=(h.state_dir/"sunshine.conf").string();
  config::sunshine.credentials_file=(h.state_dir/"unused-web-credentials.json").string();config::sunshine.prep_cmds.clear();
  config::nvhttp.pkey=(h.state_dir/"host-key.pem").string();config::nvhttp.cert=(h.state_dir/"host-cert.pem").string();
  config::nvhttp.file_state=(h.state_dir/"pairing-state.json").string();config::nvhttp.sunshine_name="Oreach Android";config::nvhttp.origin_web_ui_allowed="pc";
  config::stream.ping_timeout=std::chrono::seconds(10);config::stream.file_apps=(h.state_dir/"apps.json").string();
  config::stream.lan_encryption_mode=config::ENCRYPTION_MODE_MANDATORY;config::stream.wan_encryption_mode=config::ENCRYPTION_MODE_MANDATORY;
  config::stream.packetsize=1024;config::stream.dscp_tagging=false;
  config::input.controller=false;config::input.keyboard=h.request.at("options").at("allow_input");config::input.mouse=config::input.keyboard;
  config::input.keybindings.clear();config::input.key_repeat_delay=std::chrono::milliseconds(-1);config::input.native_pen_touch=true;
  config::audio.stream=true;config::audio.install_steam_drivers=false;
  config::video.encoder="android-mediacodec";config::video.capture="android-mediaprojection";
  config::video.dd.configuration_option=config::video_t::dd_t::config_option_e::disabled;
  config::video.dd.config_revert_on_disconnect=false;
}
std::string certificate_fingerprint(const std::filesystem::path &path) {
  auto pem=file_handler::read_file(path.c_str());auto cert=crypto::x509(pem);require(bool(cert),-26,4,"Cannot read host certificate");
  unsigned char digest[EVP_MAX_MD_SIZE];unsigned int len=0;
  require(X509_digest(cert.get(),EVP_sha256(),digest,&len)==1&&len==32,-25,4,"Certificate digest failed");
  static const char hex[]="0123456789abcdef";std::string result;result.reserve(64);
  for(unsigned int i=0;i<len;++i){result+=hex[digest[i]>>4];result+=hex[digest[i]&15];}return result;
}
}
