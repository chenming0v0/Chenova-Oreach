// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "qt_types.h"
extern "C" {
#include <libavutil/hwcontext.h>
}
class StreamingPreferences {
public:
    enum VideoDecoderSelection { VDS_AUTO, VDS_FORCE_HARDWARE, VDS_FORCE_SOFTWARE };
    enum RendererSelection { RS_PROBE_ONLY=-1, RS_AUTO, RS_VULKAN, RS_METAL, RS_AVSBDL };
};
