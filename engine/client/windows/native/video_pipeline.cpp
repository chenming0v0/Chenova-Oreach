// SPDX-License-Identifier: GPL-3.0-only
#include "video_pipeline.h"
#include <limits>
namespace oreach::windows {
Video::~Video() { stop(); cleanup(); }
void Video::options(bool hw, bool native_input, oreach_windows_input_v1 callback, void* userdata) {
    std::lock_guard lock(control_); require(!configured_, -8, 10, "Video options require idle sink");
    hardware_ = hw; input_.configure(native_input, callback, userdata);
}
void Video::setup(const oreach_media_video_format_v1& f) {
    std::lock_guard lock(control_);
    require(!configured_, -8, 10, "Video already configured");
    require(valid(&f) && f.reserved == 0 && f.width >= 16 && f.width <= 4096 && f.height >= 16 && f.height <= 2160 && f.fps >= 1 && f.fps <= 120 && f.colorspace <= 2, -2, 10, "Invalid video format");
    require(f.codec == OREACH_MEDIA_CODEC_H264 && f.bit_depth == 8 && f.hdr == 0, -3, 10, "Only H264 SDR 8-bit is enabled");
    configured_ = true; format_ = f;
    decoder_.open(f, hardware_);
    stopping_ = false; started_ = false; need_key_ = true;
    std::promise<void> ready; auto future = ready.get_future();
    render_thread_ = std::thread(&Video::render_loop, this, std::move(ready));
    future.get();
}
void Video::start() {
    std::lock_guard lock(control_);
    require(configured_ && render_thread_.joinable() && !stopping_ && !started_, -8, 10, "Video not ready");
    decode_thread_ = std::thread(&Video::decode_loop, this); started_ = true;
}
int Video::submit(const oreach_media_video_frame_v1& f) {
    require(valid(&f) && same(f.context, events_.context) && valid_bytes(f.bytes, 32 * 1024 * 1024) && f.bytes.len
            && f.pts_us <= uint64_t(std::numeric_limits<int64_t>::max()) && f.colorspace <= 2 && !(f.flags & ~1u), -2, 10, "Invalid H264 access unit");
    bool request = false;
    {
        std::lock_guard lock(mutex_);
        if (stopping_) return 0;
        require(started_, -8, 10, "Video has not started");
        ++counters_.received;
        if (packets_.size() >= 3 || (!packets_.empty() && clock_us() - packets_.front().tag.queued > 50000)) {
            counters_.dropped += packets_.size(); packets_.clear(); frames_.clear(); ++epoch_; need_key_ = true; request = true;
        }
        bool key = (f.flags & OREACH_MEDIA_FRAME_KEY) != 0;
        if (need_key_ && !key) { ++counters_.dropped; request = true; }
        else {
            if (key) need_key_ = false;
            packets_.push_back(AccessUnit{{f.bytes.data, f.bytes.data + f.bytes.len}, {f.frame_index, f.pts_us, clock_us(), f.colorspace}, key, epoch_});
        }
    }
    wake_.notify_all();
    // 异步恢复也立即通知，不能依赖下一包才触发 IDR。
    if (request) events_.emit(OREACH_MEDIA_EVENT_IDR_REQUESTED);
    return request ? OREACH_MEDIA_NEED_IDR : 0;
}
void Video::decode_loop() noexcept {
    try {
        uint64_t decoder_epoch = 0;
        while (!stopping_) {
            AccessUnit packet;
            {
                std::unique_lock lock(mutex_); wake_.wait(lock, [&]{ return stopping_ || !packets_.empty(); });
                if (stopping_) break;
                packet = std::move(packets_.front()); packets_.pop_front();
            }
            bool recover = clock_us() - packet.tag.queued > 50000;
            if (decoder_epoch != packet.epoch) { decoder_.reset(); decoder_epoch = packet.epoch; }
            try {
                if (!recover) decoder_.decode(packet, [&](Decoded frame) {
                    ++counters_.decoded;
                    events_.emit(OREACH_MEDIA_EVENT_FRAME_DECODED, frame.tag.index, frame.tag.pts);
                    std::lock_guard lock(mutex_);
                    if (stopping_ || epoch_ != packet.epoch) return;
                    if (frames_.size() == 2) { frames_.pop_front(); ++counters_.dropped; }
                    frames_.push_back(std::move(frame)); wake_.notify_all();
                });
            } catch (const Failure& f) {
                if (f.code != OREACH_MEDIA_NEED_IDR) throw;
                recover = true;
                if (decoder_.hardware()) decoder_.open(format_, false);
            }
            if (recover) {
                {
                    std::lock_guard lock(mutex_); counters_.dropped += packets_.size() + 1;
                    packets_.clear(); frames_.clear(); ++epoch_; need_key_ = true;
                }
                decoder_.reset(); events_.emit(OREACH_MEDIA_EVENT_IDR_REQUESTED);
            }
        }
    } catch (...) {
        stopping_ = true; wake_.notify_all();
        try { events_.failure(-12, "decoder_unavailable", "decode", "Video decoder failed"); } catch (...) {}
    }
}
void Video::stats(const char* name, uint64_t pts, uint64_t time) {
    std::ostringstream s;
    s << "{\"frames_received\":" << counters_.received << ",\"frames_decoded\":" << counters_.decoded
      << ",\"frames_presented\":" << counters_.presented << ",\"last_presented_pts_us\":" << pts
      << ",\"last_presented_monotonic_us\":" << time << ",\"audio_packets_received\":" << counters_.audio_packets
      << ",\"audio_frames_decoded\":" << counters_.audio_decoded << ",\"audio_frames_played\":" << counters_.audio_played
      << ",\"audio_frames_captured\":0,\"video_packets_dropped\":" << counters_.dropped
      << ",\"oversize_datagrams\":0,\"video_queue_age_us\":" << counters_.age
      << ",\"decoder_name\":" << quote(name) << ",\"encoder_name\":null,\"audio_source\":"
      << (counters_.audio_played ? "\"sdl_device_callback\"" : "\"none\"") << "}";
    events_.emit(OREACH_MEDIA_EVENT_STATISTICS, 0, 0, 0, s.str());
}
void Video::render_loop(std::promise<void> ready) noexcept {
    bool ready_sent = false;
    try {
        Renderer renderer; renderer.open(hwnd_, hardware_);
        input_.focus((SDL_GetWindowFlags(renderer.window()) & SDL_WINDOW_INPUT_FOCUS) != 0);
        ready.set_value(); ready_sent = true;
        uint64_t last_index = 0; bool presented = false;
        while (!stopping_) {
            if (!IsWindow(hwnd_)) {
                events_.emit(OREACH_MEDIA_EVENT_STOP_REQUESTED, 0, 0, 0, "\"surface_lost\""); stop(); break;
            }
            SDL_Event event;
            while (SDL_PollEvent(&event)) {
                if (event.type == SDL_RENDER_TARGETS_RESET || event.type == SDL_RENDER_DEVICE_RESET) renderer.invalidate();
                if (started_) input_.handle(event, renderer, int(format_.width), int(format_.height));
            }
            Decoded frame; std::wstring screenshot;
            {
                std::unique_lock lock(mutex_);
                wake_.wait_for(lock, std::chrono::milliseconds(5), [&]{ return stopping_ || !frames_.empty(); });
                if (stopping_) break;
                if (frames_.empty()) continue;
                frame = std::move(frames_.back()); counters_.dropped += frames_.size() - 1; frames_.clear();
                screenshot = screenshot_;
            }
            if (presented && frame.tag.index <= last_index) continue;
            counters_.age = clock_us() - frame.tag.queued;
            if (renderer.present(frame, screenshot)) {
                ++counters_.presented; last_index = frame.tag.index; presented = true;
                events_.emit(OREACH_MEDIA_EVENT_FRAME_PRESENTED, frame.tag.index, frame.tag.pts);
                if (!screenshot.empty()) { std::lock_guard lock(mutex_); if (screenshot_ == screenshot) screenshot_.clear(); }
                // 名称由输出像素的实际类型记录；硬解失败退软后不能仍显示 auto。
                const char* name = frame.tag.hardware ? "ffmpeg-h264-d3d11va-copyback" : "ffmpeg-h264-software";
                if (counters_.presented == 1 || counters_.presented % 30 == 0) stats(name, frame.tag.pts, clock_us());
            }
        }
        input_.release();
    } catch (const Failure& failure) {
        stopping_ = true; wake_.notify_all();
        if (!ready_sent) { try { ready.set_exception(std::current_exception()); } catch (...) {} }
        else { try { events_.failure(failure.code, code_name(failure.code), failure.stage == 13 ? "input" : "present", failure.what()); } catch (...) {} }
        try { input_.release(); } catch (...) {}
    } catch (...) {
        stopping_ = true; wake_.notify_all();
        if (!ready_sent) { try { ready.set_exception(std::current_exception()); } catch (...) {} }
        else { try { events_.failure(-25, "native_failure", "present", "Presentation or input failed"); } catch (...) {} }
        try { input_.release(); } catch (...) {}
    }
}
void Video::stop() noexcept { stopping_ = true; started_ = false; wake_.notify_all(); }
void Video::cleanup() {
    std::lock_guard lock(control_); stop();
    if (decode_thread_.joinable()) decode_thread_.join();
    if (render_thread_.joinable()) render_thread_.join();
    std::lock_guard queue_lock(mutex_); packets_.clear(); frames_.clear(); screenshot_.clear(); configured_ = false;
}
bool Video::clean() { std::lock_guard lock(control_); return !configured_ && !decode_thread_.joinable() && !render_thread_.joinable(); }
void Video::readback(const std::wstring& path) {
    std::lock_guard lock(mutex_); require(!stopping_, -8, 11, "No active renderer");
    require(screenshot_.empty(), -4, 11, "Readback already pending"); screenshot_ = path;
}
}
