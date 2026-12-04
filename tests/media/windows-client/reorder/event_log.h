// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "fixture.h"
#include <fstream>
#include <mutex>
#include <set>
#include <string>

namespace reorder {
struct Event {
    uint32_t kind;
    uint64_t index, pts, monotonic_us, observed_us;
};
struct TracePoint {
    uint64_t at;
    size_t decoded = 0, presented = 0, count = 0;
};
class EventLog {
    mutable std::mutex mutex_;
    std::ofstream log_;
    std::vector<Event> events_;
public:
    explicit EventLog(const std::filesystem::path& path) : log_(path) {
        ensure(bool(log_), "Cannot create raw event log");
    }
    static void OREACH_MEDIA_CALL callback(void* userdata, const oreach_media_event_v1* event) {
        auto& self = *static_cast<EventLog*>(userdata);
        std::lock_guard lock(self.mutex_);
        auto observed = oreach::windows::clock_us();
        self.events_.push_back({event->kind, event->frame_index, event->pts_us, event->monotonic_us, observed});
        std::string payload;
        if (event->payload.len) payload.assign(reinterpret_cast<const char*>(event->payload.data), size_t(event->payload.len));
        self.log_ << "{\"record\":\"event\",\"observed_us\":" << observed
                  << ",\"kind\":" << event->kind << ",\"frame_index\":" << event->frame_index
                  << ",\"pts_us\":" << event->pts_us << ",\"monotonic_us\":" << event->monotonic_us
                  << ",\"media_id\":" << event->context.media_id << ",\"generation\":" << event->context.generation
                  << ",\"wire_media_id\":" << event->context.wire_media_id << ",\"status\":" << event->status
                  << ",\"payload\":" << oreach::windows::quote(payload) << "}\n" << std::flush;
    }
    // 阶段和提交与回调共用一把锁，计数快照与日志顺序属于同一观察时刻。
    TracePoint record(const std::string& fields) {
        std::lock_guard lock(mutex_);
        TracePoint point{oreach::windows::clock_us()};
        point.count = events_.size();
        for (const auto& event : events_) {
            point.decoded += event.kind == OREACH_MEDIA_EVENT_FRAME_DECODED;
            point.presented += event.kind == OREACH_MEDIA_EVENT_FRAME_PRESENTED;
        }
        log_ << '{' << fields << ",\"observed_us\":" << point.at
             << ",\"decoded\":" << point.decoded << ",\"presented\":" << point.presented
             << ",\"event_count\":" << point.count << "}\n" << std::flush;
        ensure(bool(log_), "Cannot write phase/submit evidence");
        return point;
    }
    oreach_media_events_v1 table() {
        auto result = oreach::windows::header<oreach_media_events_v1>();
        result.userdata = this; result.on_event = callback; return result;
    }
    std::vector<Event> snapshot() const { std::lock_guard lock(mutex_); return events_; }
    size_t count(uint32_t kind) const {
        size_t count = 0;
        for (const auto& event : snapshot()) count += event.kind == kind;
        return count;
    }
    void validate(const Fixture& fixture, size_t submitted, bool hidden) const {
        auto events = snapshot();
        std::set<uint64_t> decoded, presented;
        size_t display = 0;
        int previous = -1;
        for (const auto& event : events) {
            ensure(event.kind != OREACH_MEDIA_EVENT_ERROR && event.kind != OREACH_MEDIA_EVENT_IDR_REQUESTED,
                   "Unexpected decoder error or IDR request in identity fixture");
            if (event.kind == OREACH_MEDIA_EVENT_FRAME_DECODED) {
                ensure(display < fixture.presentation.size(), "Extra decoded output");
                size_t decode = fixture.presentation[display++];
                const auto& unit = fixture.units[decode];
                ensure(decode < submitted && event.index == unit.index && event.pts == unit.pts,
                       "Decoded output identity differs from ffprobe presentation order");
                ensure(decoded.insert(event.index).second, "Duplicate decoded identity");
            } else if (event.kind == OREACH_MEDIA_EVENT_FRAME_PRESENTED) {
                ensure(event.index >= IndexBase && event.index - IndexBase < submitted, "Unknown presented identity");
                const auto& unit = fixture.units[size_t(event.index - IndexBase)];
                ensure(decoded.count(event.index) && event.pts == unit.pts && int(unit.display) > previous,
                       "Presented output identity/order differs from decoded frame");
                ensure(presented.insert(event.index).second, "Presentation counted more than once");
                previous = int(unit.display);
            }
        }
        ensure(fixture.reordered ? decoded.size() >= submitted - 3 && decoded.size() < submitted
                                 : decoded.size() == submitted,
               "Decoded coverage does not match the stream contract");
        ensure(hidden ? presented.empty() : presented.size() >= 12, "Actual Present coverage threshold failed");
    }
};
}
