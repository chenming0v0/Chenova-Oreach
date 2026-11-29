# SPDX-License-Identifier: AGPL-3.0-only
# Sunshine @738edb646494753fed1a4e4155389ae8e6e11fba；仅固定协议核心。
set(OREACH_SUNSHINE_CORE_FILES
    nvhttp.cpp httpcommon.cpp rtsp.cpp stream.cpp crypto.cpp input.cpp network.cpp
    config.cpp file_handler.cpp logging.cpp globals.cpp stat_trackers.cpp)
set(OREACH_SUNSHINE_CORE_SOURCES)
foreach(file IN LISTS OREACH_SUNSHINE_CORE_FILES)
    list(APPEND OREACH_SUNSHINE_CORE_SOURCES "${OREACH_SUNSHINE_PATCHED}/src/${file}")
endforeach()
list(APPEND OREACH_SUNSHINE_CORE_SOURCES
    "${OREACH_SUNSHINE_COMMON_C_DIR}/src/RtspParser.c"
    "${OREACH_SUNSHINE_COMMON_C_DIR}/src/Input.h"
    "${OREACH_SUNSHINE_COMMON_C_DIR}/src/Rtsp.h"
    "${OREACH_SUNSHINE_COMMON_C_DIR}/src/Video.h"
    "${OREACH_NANORS_DIR}/rs.c"
    "${OREACH_NANORS_DIR}/deps/obl/oblas_common.c"
    "${OREACH_NANORS_DIR}/deps/obl/oblas_lite.c")
set(OREACH_ANDROID_HOST_SOURCES
    native/sunshine_core_adapter.cpp native/abi_support.cpp native/pairing_android.cpp
    native/platform_android.cpp native/apps_android.cpp native/config_android.cpp
    native/video_mediacodec.cpp native/audio_android.cpp native/input_android.cpp)
