// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "mode_probe.h"
struct SDL_Window;
class FFmpegVideoDecoder;
namespace oreach::windows {
// window 及独占 SDL 由外层持有；返回前已 join 上游所有线程并释放桥。
DecoderModeProbe configure_decoder_mode(SDL_Window* window, DecoderMode mode, DecoderCodec codec = DecoderCodec::H264);
// Verifies an actual decoder configuration on the selected hardware device at exact dimensions.
bool decoder_hardware_mode(FFmpegVideoDecoder& decoder, DecoderMode mode, DecoderCodec codec);
}
