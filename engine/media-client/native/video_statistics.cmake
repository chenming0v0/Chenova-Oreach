# SPDX-License-Identifier: GPL-3.0-only
# 在构建目录生成接收观测副本，统计位置位于解密之后、RTP 重组之前。
get_target_property(_video_source_dir moonlight-common-c SOURCE_DIR)
file(READ "${_video_source_dir}/src/VideoStream.c" _video_source)
string(REPLACE [=[static void VideoReceiveThreadProc(void* context) {]=] [=[extern void oreach_moonlight_video_packet(unsigned short sequence);

static void VideoReceiveThreadProc(void* context) {]=] _video_source "${_video_source}")
string(REPLACE [=[            // If this frame is below our current frame number, discard it before decryption
            // to save CPU cycles decrypting FEC shards for a frame we already reassembled.
            //
            // Since this is happening _before_ decryption, this packet is not trusted yet.
            // It's imperative that we do not mutate any state based on this packet until
            // after it has been decrypted successfully!
            //
            // It's possible for an attacker to inject a fake packet that has any value of
            // header fields they want, however this provides them no benefit because we will
            // simply drop said packet here (if it's below the current frame number) or it
            // will pass this check and be dropped during decryption (if contents is tampered)
            // or after decryption in the RTP queue (if it's a replay of a previous authentic
            // packet from the host).
            //
            // In short, an attacker spoofing this value via MITM or sending malicious values
            // impersonating the host from off-link doesn't gain them anything. If they have
            // a true MITM, they can DoS our connection by just dropping all our traffic, so
            // tampering with packets to fail this check doesn't accomplish anything they
            // couldn't already do. If they're not on-link, we just throw their malicious
            // traffic away (as mentioned in the paragraph above) and continue accepting
            // legitmate video traffic.
            if (encHeader->frameNumber && LE32(encHeader->frameNumber) < RtpvGetCurrentFrameNumber(&rtpQueue)) {
                continue;
            }

            // Replay detection is handled by the check above and in the RtpFecQueue
]=] [=[            // 重放包由解密后的帧号判断和 RTP 重组队列处理。
]=] _video_source "${_video_source}")
string(REPLACE [=[        packet->ssrc = BE32(packet->ssrc);

        queueStatus]=] [=[        packet->ssrc = BE32(packet->ssrc);
        // 先统计认证解密后的序号，已完成帧的 FEC 尾包也必须计入接收。
        oreach_moonlight_video_packet(packet->sequenceNumber);
        if (encrypted) {
            PENC_VIDEO_HEADER encHeader = (PENC_VIDEO_HEADER)encryptedBuffer;
            if (encHeader->frameNumber && LE32(encHeader->frameNumber) < RtpvGetCurrentFrameNumber(&rtpQueue)) {
                continue;
            }
        }

        queueStatus]=] _video_source "${_video_source}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/VideoStream-observed.c" "${_video_source}")
get_target_property(_common_sources moonlight-common-c SOURCES)
set(_observed_sources)
foreach(_source IN LISTS _common_sources)
  get_filename_component(_name "${_source}" NAME)
  if(_name STREQUAL "VideoStream.c")
    list(APPEND _observed_sources "${CMAKE_CURRENT_BINARY_DIR}/VideoStream-observed.c")
  elseif(_name STREQUAL "InputStream.c")
    list(APPEND _observed_sources "${CMAKE_CURRENT_LIST_DIR}/cursor_mode.c")
  elseif(IS_ABSOLUTE "${_source}" OR _source MATCHES "^\\$<")
    list(APPEND _observed_sources "${_source}")
  else()
    list(APPEND _observed_sources "${_video_source_dir}/${_source}")
  endif()
endforeach()
set_property(TARGET moonlight-common-c PROPERTY SOURCES "${_observed_sources}")
target_include_directories(moonlight-common-c PRIVATE "${_video_source_dir}/src")
