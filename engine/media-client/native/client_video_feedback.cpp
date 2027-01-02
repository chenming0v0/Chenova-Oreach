// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
#include "../../video_fec_feedback.h"

extern "C" {
bool LiIsOreachVideoFecFeedbackEnabled(void);
uint32_t LiGetOreachVideoFecFeedbackGeneration(void);
int LiSendVideoFecFeedbackV1(const uint8_t* payload,size_t length);
}

namespace om {
// Called only by the input worker, while the existing Moonlight control stream is live.
// Reports are consumed once; send failure intentionally drops that report, never queues retries.
void poll_video_feedback(Client& c,uint64_t now) {
    if(!c.connected || c.cancelled || !LiIsOreachVideoFecFeedbackEnabled()) return;
    if(c.last_video_feedback_us && (now<c.last_video_feedback_us || now-c.last_video_feedback_us<100000)) return;
    c.last_video_feedback_us=now;
    const auto generation=LiGetOreachVideoFecFeedbackGeneration();
    if(!generation) return;
    const auto sample=c.video_receive.take_report(now);
    if(!sample.valid || sample.coverage_truncated || !sample.has_sequence_range ||
       sample.window_end_us<=sample.window_start_us) return;
    const auto duration=sample.window_end_us-sample.window_start_us;
    if(duration<50000 || duration>500000) return;
    // Do not silently wrap or clamp counters into inconsistent on-wire denominators.
    if(sample.received_bytes>UINT32_MAX || sample.expected_packets>UINT32_MAX ||
       sample.received_packets>UINT32_MAX || sample.missing_packets>UINT32_MAX ||
       sample.completed_blocks>UINT32_MAX || sample.recovered_blocks>UINT32_MAX ||
       sample.failed_blocks>UINT32_MAX || sample.timed_out_frames>UINT32_MAX) return;
    oreach_video_fec_feedback_v1 report{};
    report.stream_generation=generation;
    report.report_sequence=sample.report_sequence;
    report.window_us=static_cast<uint32_t>(duration);
    report.first_sequence=sample.first_sequence;
    report.last_sequence=sample.last_sequence;
    report.has_sequence_range=1;
    report.received_bytes=static_cast<uint32_t>(sample.received_bytes);
    report.expected_packets=static_cast<uint32_t>(sample.expected_packets);
    report.received_packets=static_cast<uint32_t>(sample.received_packets);
    report.missing_packets=static_cast<uint32_t>(sample.missing_packets);
    report.completed_blocks=static_cast<uint32_t>(sample.completed_blocks);
    report.recovered_blocks=static_cast<uint32_t>(sample.recovered_blocks);
    report.failed_blocks=static_cast<uint32_t>(sample.failed_blocks);
    report.timed_out_frames=static_cast<uint32_t>(sample.timed_out_frames);
    report.longest_gap=sample.longest_gap;
    uint32_t rtt=0,variance=0;
    if(LiGetEstimatedRttInfo(&rtt,&variance)) {
        report.has_round_trip=1; report.round_trip_ms=rtt;
        // ENet RTT variance is a jitter proxy, not an RTP inter-arrival calculation.
        report.has_jitter=1; report.jitter_ms=variance;
        c.video_receive.record_path(rtt,true,variance,true,now);
    }
    uint8_t payload[OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE];
    if(oreach_video_fec_feedback_encode(&report,payload,sizeof(payload)))
        (void)LiSendVideoFecFeedbackV1(payload,sizeof(payload));
}
} // namespace om
