// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <optional>

namespace om {
// Bounded receiver-side aggregate for one stream generation; packet slots cover 4096 serials.
struct VideoReceiveSnapshot {
    uint64_t window_start_us=0, window_end_us=0, report_sequence=0;
    bool valid=true, coverage_truncated=false;
    uint16_t first_sequence=0, last_sequence=0;
    bool has_sequence_range=false;
    uint64_t expected_packets=0, received_packets=0, missing_packets=0;
    uint64_t received_bytes=0, recovered_bytes=0;
    uint64_t out_of_order_packets=0, late_packets=0;
    uint64_t recovered_blocks=0, completed_blocks=0, failed_blocks=0, timed_out_frames=0;
    uint32_t round_trip_ms=0, jitter_ms=0;
    bool has_round_trip=false, has_jitter=false;
    uint32_t current_gap=0, longest_gap=0;
    bool has_current_gap=false; // No sender deadline/coverage means the live tail is unknown.
};

class VideoReceiveStatistics {
    static constexpr uint64_t window_us=500'000;
    static constexpr uint64_t settle_us=100'000;
    static constexpr size_t capacity=1024;
    static constexpr size_t packet_capacity=4096;
    struct Packet { uint64_t serial=~uint64_t(0), at_us=0, bytes=0; bool out_of_order=false; };
    struct Event { uint64_t at_us=0, bytes=0, count=0; };
    struct Path { uint64_t at_us=0; uint32_t rtt_ms=0, jitter_ms=0; bool has_rtt=false, has_jitter=false; };
    mutable std::mutex mutex_;
    std::array<Packet,packet_capacity> packets_{};
    std::array<Event,capacity> recoveries_{}, completed_{}, failed_{}, frame_timeouts_{}, late_events_{};
    std::array<Path,capacity> paths_{};
    size_t recovery_head_=0, recovery_size_=0, completed_head_=0, completed_size_=0;
    size_t failed_head_=0, failed_size_=0, frame_timeout_head_=0, frame_timeout_size_=0;
    size_t late_head_=0, late_size_=0, path_head_=0, path_size_=0;
    std::optional<uint16_t> highest_sequence_;
    uint64_t highest_serial_=0, last_report_us_=0, report_sequence_=0;
    std::optional<uint64_t> reported_serial_;
    uint64_t overwritten_at_us_=0, first_observation_us_=0;

    static bool in_window(uint64_t at, uint64_t start, uint64_t end) { return at>start && at<=end; }
    static void add_event(std::array<Event,capacity>& ring, size_t& head, size_t& size, uint64_t now, uint64_t count=1, uint64_t bytes=0) {
        ring[head]={now,bytes,count}; head=(head+1)%capacity; if(size<capacity) ++size;
    }
    static uint64_t event_count(const std::array<Event,capacity>& ring, size_t head, size_t size, uint64_t start, uint64_t end, uint64_t* bytes=nullptr) {
        uint64_t count=0;
        for(size_t n=0;n<size;++n) {
            const auto& event=ring[(head+capacity-size+n)%capacity];
            if(in_window(event.at_us,start,end)) { count+=event.count; if(bytes) *bytes+=event.bytes; }
        }
        return count;
    }
    VideoReceiveSnapshot collect_locked(uint64_t now_us, uint64_t start_us) const {
        VideoReceiveSnapshot out; out.window_start_us=start_us; out.window_end_us=now_us;
        out.late_packets=event_count(late_events_,late_head_,late_size_,start_us,now_us);
        out.recovered_blocks=event_count(recoveries_,recovery_head_,recovery_size_,start_us,now_us,&out.recovered_bytes);
        out.completed_blocks=event_count(completed_,completed_head_,completed_size_,start_us,now_us);
        out.failed_blocks=event_count(failed_,failed_head_,failed_size_,start_us,now_us);
        out.timed_out_frames=event_count(frame_timeouts_,frame_timeout_head_,frame_timeout_size_,start_us,now_us);
        for(size_t n=0;n<path_size_;++n) {
            const auto& path=paths_[(path_head_+capacity-path_size_+n)%capacity];
            if(in_window(path.at_us,start_us,now_us)) {
                if(path.has_rtt) { out.round_trip_ms=path.rtt_ms; out.has_round_trip=true; }
                if(path.has_jitter) { out.jitter_ms=path.jitter_ms; out.has_jitter=true; }
            }
        }
        if(!highest_sequence_) return out;
        const uint64_t floor=highest_serial_>=packet_capacity-1?highest_serial_-(packet_capacity-1):0;
        uint64_t first=highest_serial_, last=highest_serial_; bool found=false;
        for(const auto& p:packets_) if(p.serial!=~uint64_t(0) && p.serial>=floor && p.serial<=highest_serial_ && in_window(p.at_us,start_us,now_us)) {
            if(!found || p.serial<first) first=p.serial;
            if(!found || p.serial>last) last=p.serial;
            found=true;
        }
        if(!found) return out;
        out.first_sequence=static_cast<uint16_t>(first); out.last_sequence=static_cast<uint16_t>(last); out.has_sequence_range=true;
        uint64_t previous_at=0; uint32_t gap=0;
        for(uint64_t serial=first;serial<=last;++serial) {
            const auto& packet=packets_[serial%packet_capacity];
            if(packet.serial==serial && in_window(packet.at_us,start_us,now_us)) {
                ++out.received_packets; out.received_bytes+=packet.bytes;
                if(packet.out_of_order) ++out.out_of_order_packets;
                if(gap>out.longest_gap) out.longest_gap=gap;
                gap=0; previous_at=packet.at_us;
            } else if(previous_at && now_us>=previous_at && now_us-previous_at>=settle_us) { ++out.missing_packets; ++gap; }
        }
        if(gap>out.longest_gap) out.longest_gap=gap;
        out.current_gap=0; out.expected_packets=out.received_packets+out.missing_packets;
        return out;
    }
public:
    // One instance per stream generation; reset discards every old-window sample.
    void reset() {
        std::lock_guard<std::mutex> lock(mutex_);
        packets_={}; recoveries_={}; completed_={}; failed_={}; frame_timeouts_={}; late_events_={}; paths_={};
        recovery_head_=recovery_size_=completed_head_=completed_size_=0;
        failed_head_=failed_size_=frame_timeout_head_=frame_timeout_size_=0;
        late_head_=late_size_=path_head_=path_size_=0;
        highest_sequence_.reset(); reported_serial_.reset(); highest_serial_=last_report_us_=report_sequence_=overwritten_at_us_=first_observation_us_=0;
    }
    // bytes is actual received payload size; duplicates do not inflate the total.
    void receive(uint16_t sequence, uint64_t bytes, uint64_t now_us) {
        std::lock_guard<std::mutex> lock(mutex_);
        uint64_t serial;
        if(!highest_sequence_) { highest_sequence_=sequence; highest_serial_=sequence; serial=highest_serial_; first_observation_us_=now_us; }
        else {
            const auto delta=static_cast<int16_t>(sequence-*highest_sequence_);
            if(delta>0) { highest_serial_+=static_cast<uint16_t>(delta); highest_sequence_=sequence; serial=highest_serial_; }
            else {
                const uint64_t age=static_cast<uint16_t>(*highest_sequence_-sequence);
                if(age>highest_serial_) { add_event(late_events_,late_head_,late_size_,now_us); return; }
                serial=highest_serial_-age;
            }
        }
        if(highest_serial_>=serial && highest_serial_-serial>=packet_capacity) { add_event(late_events_,late_head_,late_size_,now_us); return; }
        auto& slot=packets_[serial%packet_capacity];
        if(slot.serial==serial) return;
        if(reported_serial_ && serial<=*reported_serial_) { add_event(late_events_,late_head_,late_size_,now_us); return; }
        if(slot.serial!=~uint64_t(0)) overwritten_at_us_=slot.at_us;
        slot={serial,now_us,bytes,serial<highest_serial_};
    }
    void record_recovered(uint64_t bytes, uint64_t now_us) { std::lock_guard<std::mutex> lock(mutex_); add_event(recoveries_,recovery_head_,recovery_size_,now_us,1,bytes); }
    void record_completed(uint64_t now_us, uint64_t count=1) { std::lock_guard<std::mutex> lock(mutex_); add_event(completed_,completed_head_,completed_size_,now_us,count); }
    void record_timeout(uint64_t now_us, uint64_t count=1) { std::lock_guard<std::mutex> lock(mutex_); add_event(failed_,failed_head_,failed_size_,now_us,count); }
    void record_frame_timeout(uint64_t now_us, uint64_t count=1) { std::lock_guard<std::mutex> lock(mutex_); add_event(frame_timeouts_,frame_timeout_head_,frame_timeout_size_,now_us,count); }
    void record_path(uint32_t rtt_ms, bool has_rtt, uint32_t jitter_ms, bool has_jitter, uint64_t now_us) {
        std::lock_guard<std::mutex> lock(mutex_);
        paths_[path_head_]={now_us,rtt_ms,jitter_ms,has_rtt,has_jitter}; path_head_=(path_head_+1)%capacity; if(path_size_<capacity) ++path_size_;
    }
    // Rolling diagnostic view. For unique feedback, use take_report().
    VideoReceiveSnapshot snapshot(uint64_t now_us) const {
        std::lock_guard<std::mutex> lock(mutex_);
        return collect_locked(now_us,now_us>window_us?now_us-window_us:0);
    }
    // A report covers a disjoint, settled sequence interval. Late packets cannot
    // revise already-consumed intervals; 100 ms of reordering grace precedes settlement.
    VideoReceiveSnapshot take_report(uint64_t now_us) {
        std::lock_guard<std::mutex> lock(mutex_);
        const uint64_t end=now_us>=settle_us?now_us-settle_us:0;
        const uint64_t start=last_report_us_?last_report_us_:(first_observation_us_?first_observation_us_-1:end);
        VideoReceiveSnapshot out=collect_locked(end,start);
        const auto truncated=[start](const auto& ring, size_t head, size_t size) {
            return size==capacity && ring[head].at_us>start;
        };
        if(truncated(recoveries_,recovery_head_,recovery_size_) || truncated(completed_,completed_head_,completed_size_) ||
           truncated(failed_,failed_head_,failed_size_) || truncated(frame_timeouts_,frame_timeout_head_,frame_timeout_size_)) {
            out.valid=false; out.coverage_truncated=true;
        }
        out.report_sequence=++report_sequence_;
        if(end>start && end-start>window_us) { out.valid=false; out.coverage_truncated=true; }
        out.expected_packets=out.received_packets=out.missing_packets=out.received_bytes=0;
        out.out_of_order_packets=0; out.current_gap=out.longest_gap=0; out.has_sequence_range=false;
        if(end<=last_report_us_) { out.valid=false; return out; }
        if(end>start && end-start>window_us) {
            out.valid=false; out.coverage_truncated=true; last_report_us_=end;
            for(const auto& packet:packets_) if(packet.serial!=~uint64_t(0) && packet.at_us<=end && (!reported_serial_ || packet.serial>*reported_serial_)) reported_serial_=packet.serial;
            return out;
        }
        if(!highest_sequence_) return out;
        const uint64_t floor=highest_serial_>=packet_capacity-1?highest_serial_-(packet_capacity-1):0;
        uint64_t last=0, first=0; bool found=false;
        for(const auto& packet:packets_) {
            if(packet.serial==~uint64_t(0) || packet.serial<floor || packet.serial>highest_serial_ || !in_window(packet.at_us,start,end)) continue;
            if(reported_serial_ && packet.serial<=*reported_serial_) continue;
            if(!found || packet.serial>last) last=packet.serial;
            if(!found || packet.serial<first) first=packet.serial;
            found=true;
        }
        if(!found) return out;
        if(reported_serial_) first=*reported_serial_+1;
        if(first<floor || (!reported_serial_ && overwritten_at_us_ && overwritten_at_us_>=start && overwritten_at_us_<=end)) {
            out.valid=false; out.coverage_truncated=true; reported_serial_=last; last_report_us_=end; return out;
        }
        out.first_sequence=static_cast<uint16_t>(first); out.last_sequence=static_cast<uint16_t>(last); out.has_sequence_range=true;
        out.expected_packets=last-first+1;
        uint32_t gap=0;
        for(uint64_t serial=first;serial<=last;++serial) {
            const auto& packet=packets_[serial%packet_capacity];
            if(packet.serial!=~uint64_t(0) && packet.serial>serial) { out.valid=false; out.coverage_truncated=true; }
            if(packet.serial==serial && packet.at_us<=now_us) {
                ++out.received_packets; out.received_bytes+=packet.bytes;
                if(packet.out_of_order) ++out.out_of_order_packets;
                if(gap>out.longest_gap) out.longest_gap=gap;
                gap=0;
            } else { ++out.missing_packets; ++gap; }
        }
        if(gap>out.longest_gap) out.longest_gap=gap;
        out.current_gap=0; reported_serial_=last; last_report_us_=end;
        return out;
    }
};
} // namespace om
