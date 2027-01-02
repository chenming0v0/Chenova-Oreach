# SPDX-License-Identifier: GPL-3.0-only
# 在构建目录生成接收观测副本，统计位置位于解密之后、RTP 重组之前。
get_target_property(_video_source_dir moonlight-common-c SOURCE_DIR)
file(READ "${_video_source_dir}/src/VideoStream.c" _video_source)
string(REPLACE [=[static void VideoReceiveThreadProc(void* context) {]=] [=[extern void oreach_moonlight_video_packet(unsigned short sequence, unsigned int bytes);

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
        // err is the decrypted RTP length; encryption adds only ENC_VIDEO_HEADER on the wire.
        // Count actual UDP payload bytes, not reconstructed/padded shards or outer tunnel estimates.
        oreach_moonlight_video_packet(packet->sequenceNumber,
            (unsigned int)err + (encrypted ? (unsigned int)sizeof(ENC_VIDEO_HEADER) : 0));
        if (encrypted) {
            PENC_VIDEO_HEADER encHeader = (PENC_VIDEO_HEADER)encryptedBuffer;
            if (encHeader->frameNumber && LE32(encHeader->frameNumber) < RtpvGetCurrentFrameNumber(&rtpQueue)) {
                continue;
            }
        }

        queueStatus]=] _video_source "${_video_source}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/VideoStream-observed.c" "${_video_source}")

# Observe only final queue decisions. Speculative RFI is not a failed block:
# the original packets may still arrive and finish the block successfully.
file(READ "${_video_source_dir}/src/RtpVideoQueue.c" _video_queue_source)
string(REPLACE [=[#include <rs.h>]=] [=[#include <rs.h>

extern void oreach_moonlight_video_block(int completed, int recovered, unsigned int failed);
extern void oreach_moonlight_video_frame_timeout(unsigned int count);

static void oreachObserveVideoFrameGap(uint32_t current, uint32_t next) {
    // Unsigned subtraction intentionally handles wrap; reject backward/half-range jumps.
    const uint32_t distance = next - current;
    if (distance != 0 && distance < UINT32_C(0x80000000)) {
        oreach_moonlight_video_frame_timeout(distance);
    }
}]=] _video_queue_source "${_video_queue_source}")
string(REPLACE [=[static void stageCompleteFecBlock(PRTP_VIDEO_QUEUE queue) {
    unsigned int nextSeqNum = queue->bufferLowestSequenceNumber;]=] [=[static void stageCompleteFecBlock(PRTP_VIDEO_QUEUE queue) {
    unsigned int nextSeqNum = queue->bufferLowestSequenceNumber;
    // receivedDataPackets excludes locally synthesized recovery shards, including debug validation.
    oreach_moonlight_video_block(1, queue->receivedDataPackets < queue->bufferDataPackets, 0);]=] _video_queue_source "${_video_queue_source}")
string(REPLACE [=[        if (queue->pendingFecBlockList.count != 0) {
            // Report the final status of the FEC queue before dropping this frame]=] [=[        if (queue->pendingFecBlockList.count != 0) {
            oreach_moonlight_video_block(0, 0, 1);
            // Report the final status of the FEC queue before dropping this frame]=] _video_queue_source "${_video_queue_source}")
string(REPLACE [=[                if (queue->currentFrameNumber == nvPacket->frameIndex) {
                    // Discard any unsubmitted buffers from the previous frame]=] [=[                if (queue->currentFrameNumber == nvPacket->frameIndex) {
                    oreach_moonlight_video_frame_timeout(1);
                    // Discard any unsubmitted buffers from the previous frame]=] _video_queue_source "${_video_queue_source}")
string(REPLACE [=[        if (fecCurrentBlockNumber != expectedFecBlockNumber) {
            // Report the final status of the FEC queue before dropping this frame]=] [=[        if (fecCurrentBlockNumber != expectedFecBlockNumber) {
            // Blocks never seen have no packet denominator, but their advertised indices prove a gap.
            oreach_moonlight_video_block(0, 0, fecCurrentBlockNumber - expectedFecBlockNumber);
            oreach_moonlight_video_frame_timeout(1);
            if (queue->currentFrameNumber != nvPacket->frameIndex) {
                oreachObserveVideoFrameGap(queue->currentFrameNumber, nvPacket->frameIndex);
            }
            // Report the final status of the FEC queue before dropping this frame]=] _video_queue_source "${_video_queue_source}")
string(REPLACE [=[        if (queue->currentFrameNumber != nvPacket->frameIndex) {
            LC_ASSERT_VT(queue->currentFrameNumber < nvPacket->frameIndex);]=] [=[        if (queue->currentFrameNumber != nvPacket->frameIndex) {
            // The queue's current frame is already advanced after successful delivery.
            // Only an observed forward frame-index gap is counted, never idle wall-clock time.
            oreachObserveVideoFrameGap(queue->currentFrameNumber, nvPacket->frameIndex);
            LC_ASSERT_VT(queue->currentFrameNumber < nvPacket->frameIndex);]=] _video_queue_source "${_video_queue_source}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/RtpVideoQueue-observed.c" "${_video_queue_source}")
get_target_property(_common_sources moonlight-common-c SOURCES)
set(_observed_sources)
foreach(_source IN LISTS _common_sources)
  get_filename_component(_name "${_source}" NAME)
  if(_name STREQUAL "VideoStream.c")
    list(APPEND _observed_sources "${CMAKE_CURRENT_BINARY_DIR}/VideoStream-observed.c")
  elseif(_name STREQUAL "RtpVideoQueue.c")
    list(APPEND _observed_sources "${CMAKE_CURRENT_BINARY_DIR}/RtpVideoQueue-observed.c")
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
