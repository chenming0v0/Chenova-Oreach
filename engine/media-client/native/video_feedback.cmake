# SPDX-License-Identifier: AGPL-3.0-only
# Build-time Moonlight hooks for negotiated Oreach feedback over the existing ENet control stream.
get_target_property(_feedback_source_dir moonlight-common-c SOURCE_DIR)

file(READ "${_feedback_source_dir}/src/ControlStream.c" _feedback_control)
set(_control_anchor "static bool sendMessageTcp(short ptype, short paylen, const void* payload) {")
string(FIND "${_feedback_control}" "${_control_anchor}" _control_pos)
if(_control_pos EQUAL -1)
  message(FATAL_ERROR "Moonlight ControlStream.c sendMessageTcp anchor not found")
endif()
set(_control_insert [=[#include "video_fec_feedback.h"

/* Oreach negotiated aggregate feedback; payload is the fixed v1 codec bytes. */
int LiSendVideoFecFeedbackV1(const uint8_t* payload, size_t length) {
    extern bool LiIsOreachVideoFecFeedbackEnabled(void);
    if (!IS_SUNSHINE() || !LiIsOreachVideoFecFeedbackEnabled() || client == NULL || peer == NULL ||
        payload == NULL || length != OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE) return 0;
    return sendMessageEnet(0x5505, (unsigned int)length, payload,
                           CTRL_CHANNEL_GENERIC, ENET_PACKET_FLAG_UNSEQUENCED, false) ? 1 : 0;
}

]=])
string(REPLACE "${_control_anchor}" "${_control_insert}${_control_anchor}" _feedback_control "${_feedback_control}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/ControlStream-feedback.c" "${_feedback_control}")

file(READ "${_feedback_source_dir}/src/SdpGenerator.c" _feedback_sdp)
set(_sdp_anchor [=[        err |= addAttributeString(&optionHead, "x-ml-general.featureFlags", payloadStr);]=])
string(FIND "${_feedback_sdp}" "${_sdp_anchor}" _sdp_pos)
if(_sdp_pos EQUAL -1)
  message(FATAL_ERROR "Moonlight SdpGenerator.c Oreach ANNOUNCE anchor not found")
endif()
set(_sdp_insert [=[
        // Echo only the optional extension and generation offered in DESCRIBE.
        extern bool LiIsOreachVideoFecFeedbackEnabled(void);
        extern uint32_t LiGetOreachVideoFecFeedbackGeneration(void);
        if (LiIsOreachVideoFecFeedbackEnabled()) {
            err |= addAttributeString(&optionHead, "x-oreach-video.fecFeedback", "1");
            snprintf(payloadStr, sizeof(payloadStr), "%" PRIu32, LiGetOreachVideoFecFeedbackGeneration());
            err |= addAttributeString(&optionHead, "x-oreach-video.fecGeneration", payloadStr);
        }]=])
string(REPLACE "${_sdp_anchor}" "${_sdp_anchor}${_sdp_insert}" _feedback_sdp "${_feedback_sdp}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/SdpGenerator-feedback.c" "${_feedback_sdp}")

file(READ "${_feedback_source_dir}/src/RtspConnection.c" _feedback_rtsp)
set(_rtsp_parse_anchor [=[        // Look for the Sunshine encryption flags in the SDP attributes]=])
string(FIND "${_feedback_rtsp}" "${_rtsp_parse_anchor}" _rtsp_pos)
if(_rtsp_pos EQUAL -1)
  message(FATAL_ERROR "Moonlight RtspConnection.c DESCRIBE anchor not found")
endif()
set(_rtsp_insert [=[        uint32_t OreachVideoFecFeedback = 0;
        OreachVideoFecFeedbackGeneration = 0;
        OreachVideoFecFeedbackEnabled = IS_SUNSHINE() &&
            parseSdpAttributeToUInt(response.payload, "x-oreach-video.fecFeedback", &OreachVideoFecFeedback) &&
            OreachVideoFecFeedback == 1 &&
            parseSdpAttributeToUInt(response.payload, "x-oreach-video.fecGeneration", &OreachVideoFecFeedbackGeneration) &&
            OreachVideoFecFeedbackGeneration != 0;

]=])
string(REPLACE "${_rtsp_parse_anchor}" "${_rtsp_insert}${_rtsp_parse_anchor}" _feedback_rtsp "${_feedback_rtsp}")
set(_rtsp_global_anchor [=[#include "Limelight-internal.h"]=])
string(FIND "${_feedback_rtsp}" "${_rtsp_global_anchor}" _rtsp_global_pos)
if(_rtsp_global_pos EQUAL -1)
  message(FATAL_ERROR "Moonlight RtspConnection.c internal-header anchor not found")
endif()
set(_rtsp_global_insert [=[#include "Limelight-internal.h"

static bool OreachVideoFecFeedbackEnabled;
static uint32_t OreachVideoFecFeedbackGeneration;
bool LiIsOreachVideoFecFeedbackEnabled(void) {
    return OreachVideoFecFeedbackEnabled;
}
uint32_t LiGetOreachVideoFecFeedbackGeneration(void) {
    return OreachVideoFecFeedbackEnabled ? OreachVideoFecFeedbackGeneration : 0;
}]=])
string(REPLACE "${_rtsp_global_anchor}" "${_rtsp_global_insert}" _feedback_rtsp "${_feedback_rtsp}")
set(_rtsp_start_anchor [=[int performRtspHandshake(PSERVER_INFORMATION serverInfo) {]=])
string(FIND "${_feedback_rtsp}" "${_rtsp_start_anchor}" _rtsp_start_pos)
if(_rtsp_start_pos EQUAL -1)
  message(FATAL_ERROR "Moonlight RtspConnection.c handshake anchor not found")
endif()
string(REPLACE "${_rtsp_start_anchor}" "${_rtsp_start_anchor}
    OreachVideoFecFeedbackEnabled = false;
    OreachVideoFecFeedbackGeneration = 0;" _feedback_rtsp "${_feedback_rtsp}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/RtspConnection-feedback.c" "${_feedback_rtsp}")

get_target_property(_feedback_sources moonlight-common-c SOURCES)
set(_feedback_observed_sources)
foreach(_source IN LISTS _feedback_sources)
  get_filename_component(_feedback_name "${_source}" NAME)
  if(_feedback_name STREQUAL "ControlStream.c")
    list(APPEND _feedback_observed_sources "${CMAKE_CURRENT_BINARY_DIR}/ControlStream-feedback.c")
  elseif(_feedback_name STREQUAL "SdpGenerator.c")
    list(APPEND _feedback_observed_sources "${CMAKE_CURRENT_BINARY_DIR}/SdpGenerator-feedback.c")
  elseif(_feedback_name STREQUAL "RtspConnection.c")
    list(APPEND _feedback_observed_sources "${CMAKE_CURRENT_BINARY_DIR}/RtspConnection-feedback.c")
  else()
    list(APPEND _feedback_observed_sources "${_source}")
  endif()
endforeach()
set_property(TARGET moonlight-common-c PROPERTY SOURCES "${_feedback_observed_sources}")
target_include_directories(moonlight-common-c PRIVATE "${_feedback_source_dir}/src" "${CMAKE_CURRENT_SOURCE_DIR}/..")
