// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <cstdint>
#include <string_view>
namespace rtsp_stream { struct launch_session_t; void android_reset_server(); }
namespace stream { bool android_start_broadcast(); void android_stop_broadcast(); }
namespace video { struct config_t; }
namespace audio { struct config_t; }
namespace oreach::android_host {
/** @brief 仅在实际监听 socket 绑定成功后通知准备线程。 */
void listener_ready(uint16_t port);
bool authorized_certificate(std::string_view certificate);
bool pairing_allowed(std::string_view unique_id);
bool prepare_display(const rtsp_stream::launch_session_t &);
bool accept_stream(const video::config_t &, const audio::config_t &);
void revert_display();
void release_input();
void session_hang();
}
