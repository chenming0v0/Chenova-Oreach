// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <atomic>
#include <memory>
#include <string>
#include <vector>
namespace rtsp_stream { struct launch_session_t; }
namespace oreach::android_host {
inline constexpr int screen_app_id = 124658286;
struct ScreenApp { std::string name, id; };
/** @brief Android Screen 是已授权的采集会话，应用启动不创建桌面子进程。 */
class AndroidApps {
 public:
  int execute(int, std::shared_ptr<rtsp_stream::launch_session_t>);
  int running() const;
  const std::vector<ScreenApp> &get_apps() const;
  std::string get_app_image(int) const;
  std::string get_last_run_app_name() const;
  void terminate();
  void reset();
 private:
  std::atomic_bool active_{false};
  const std::vector<ScreenApp> apps_{{"Android Screen", std::to_string(screen_app_id)}};
};
extern AndroidApps apps;
void refresh_apps(const std::string &);
}
