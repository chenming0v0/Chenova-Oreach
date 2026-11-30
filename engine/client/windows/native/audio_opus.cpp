// SPDX-License-Identifier: GPL-3.0-only
// SDL 设备参数与有界延迟策略参考 Moonlight Qt sdlaud.cpp；见 SOURCES.md。
#include "audio_opus.h"
#include <algorithm>
namespace oreach::windows {
Audio::~Audio() { stop(); cleanup(); }
void Audio::muted(bool value) {
    std::lock_guard lock(control_); require(!configured_, -8, 12, "Audio options require idle sink");
    muted_.store(value, std::memory_order_release);
    volume_.store(value ? 0u : 100u, std::memory_order_release);
}
void Audio::volume(uint32_t percent) {
    require(percent <= 100, -2, 12, "Invalid audio volume");
    std::lock_guard control_lock(control_);
    volume_.store(percent, std::memory_order_release);
    if (!percent) {
        if (device_) SDL_LockAudioDevice(device_);
        {
            std::lock_guard queue_lock(mutex_);
            packets_.clear(); std::fill(ring_.begin(), ring_.end(), 0.0f); used_ = read_ = 0;
        }
        if (device_) SDL_UnlockAudioDevice(device_);
    }
}
void Audio::setup(const oreach_media_audio_format_v1& f) {
    std::lock_guard lock(control_);
    require(!configured_, -8, 12, "Audio already configured");
    require(valid(&f) && (f.sample_rate == 8000 || f.sample_rate == 12000 || f.sample_rate == 16000 || f.sample_rate == 24000 || f.sample_rate == 48000)
            && f.channels >= 1 && f.channels <= 8 && f.streams >= 1 && f.streams <= f.channels
            && f.coupled_streams <= f.streams && f.streams + f.coupled_streams <= f.channels
            && f.samples_per_frame > 0 && f.samples_per_frame <= f.sample_rate * 120 / 1000, -2, 12, "Invalid Opus format");
    for (unsigned i = 0; i < f.channels; ++i)
        require(f.mapping[i] == 255 || f.mapping[i] < f.streams + f.coupled_streams, -2, 12, "Invalid Opus channel map");
    format_ = f; configured_ = true;
    if (muted_.load(std::memory_order_acquire)) return;
    int error = OPUS_OK;
    decoder_ = opus_multistream_decoder_create(f.sample_rate, f.channels, f.streams, f.coupled_streams, f.mapping, &error);
    require(decoder_ && error == OPUS_OK, -13, 12, "Opus decoder unavailable");
    SDL_SetMainReady();
    require(SDL_InitSubSystem(SDL_INIT_AUDIO) == 0, -13, 12, "SDL audio unavailable"); initialized_ = true;
    ring_.resize(size_t(f.sample_rate) * f.channels / 20);
    SDL_AudioSpec desired{}, obtained{};
    desired.freq = int(f.sample_rate); desired.format = AUDIO_F32SYS; desired.channels = Uint8(f.channels);
    desired.samples = 512; desired.callback = consume; desired.userdata = this;
    device_ = SDL_OpenAudioDevice(nullptr, 0, &desired, &obtained, 0);
    require(device_ != 0, -13, 12, "Audio output device unavailable");
}
void Audio::start() {
    std::lock_guard lock(control_);
    require(configured_ && stopping_ && !worker_.joinable(), -8, 12, "Audio not ready");
    stopping_ = false;
    if (muted_.load(std::memory_order_acquire)) return;
    require(device_ && decoder_, -13, 12, "Audio setup incomplete");
    worker_ = std::thread(&Audio::run, this);
    SDL_PauseAudioDevice(device_, 0);
}
void Audio::submit(const oreach_media_audio_packet_v1& p) {
    require(valid(&p) && same(p.context, events_.context) && valid_bytes(p.bytes, 65536) && p.bytes.len, -2, 12, "Invalid Opus packet");
    std::lock_guard lock(mutex_);
    if (stopping_ || muted_.load(std::memory_order_acquire) || volume_.load(std::memory_order_acquire) == 0) return;
    ++counters_.audio_packets;
    // Opus 包只在回调内复制；最多排 12 包，PCM 固定 50ms。
    if (packets_.size() >= 12) packets_.pop_front();
    packets_.emplace_back(p.bytes.data, p.bytes.data + p.bytes.len); wake_.notify_one();
}
void SDLCALL Audio::consume(void* userdata, Uint8* stream, int len) noexcept {
    auto& self = *static_cast<Audio*>(userdata);
    std::memset(stream, 0, size_t(len));
    if (self.stopping_ || self.volume_.load(std::memory_order_acquire) == 0) return;
    std::lock_guard lock(self.mutex_);
    size_t samples = std::min(self.used_, size_t(len) / sizeof(float));
    samples -= samples % self.format_.channels;
    auto* out = reinterpret_cast<float*>(stream);
    const float gain = float(self.volume_.load(std::memory_order_relaxed)) / 100.0f;
    for (size_t i = 0; i < samples; ++i) { out[i] = self.ring_[self.read_] * gain; self.read_ = (self.read_ + 1) % self.ring_.size(); }
    self.used_ -= samples;
    // 仅统计设备回调消费的媒体采样；欠载补零不算已播放。
    self.counters_.audio_played += samples / self.format_.channels;
}
void Audio::run() noexcept {
    try {
        std::vector<float> pcm(size_t(format_.sample_rate) * 120 / 1000 * format_.channels);
        uint64_t reported = 0, last_progress = clock_us();
        while (!stopping_) {
            std::vector<uint8_t> packet;
            {
                std::unique_lock lock(mutex_); wake_.wait_for(lock, std::chrono::milliseconds(10), [&]{ return stopping_ || !packets_.empty(); });
                if (stopping_) break;
                if (!packets_.empty()) { packet = std::move(packets_.front()); packets_.pop_front(); }
            }
            require(SDL_GetAudioDeviceStatus(device_) == SDL_AUDIO_PLAYING, -13, 12, "Audio device lost");
            if (volume_.load(std::memory_order_acquire) == 0) continue;
            if (!packet.empty()) {
                int frames = opus_multistream_decode_float(decoder_, packet.data(), opus_int32(packet.size()), pcm.data(), int(format_.sample_rate * 120 / 1000), 0);
                require(frames > 0, -13, 12, "Opus decode failed");
                counters_.audio_decoded += frames;
                std::lock_guard lock(mutex_);
                if (volume_.load(std::memory_order_acquire) == 0) { packets_.clear(); std::fill(ring_.begin(), ring_.end(), 0.0f); used_ = read_ = 0; continue; }
                size_t count = size_t(frames) * format_.channels;
                size_t skip = count > ring_.size() ? count - ring_.size() : 0;
                count -= skip;
                size_t discard = used_ + count > ring_.size() ? used_ + count - ring_.size() : 0;
                read_ = (read_ + discard) % ring_.size(); used_ -= discard;
                for (size_t i = 0; i < count; ++i) ring_[(read_ + used_ + i) % ring_.size()] = pcm[skip + i];
                used_ += count;
            }
            uint64_t played = counters_.audio_played.load();
            if (played != reported) { events_.emit(OREACH_MEDIA_EVENT_AUDIO_PLAYED, 0, 0, played); reported = played; last_progress = clock_us(); }
            std::lock_guard lock(mutex_);
            if (!used_) last_progress = clock_us();
            require(clock_us() - last_progress < 2000000, -13, 12, "Audio output stopped consuming samples");
        }
    } catch (...) {
        stopping_ = true;
        try { events_.failure(-13, "audio_unavailable", "audio", "Opus decode or audio output failed"); } catch (...) {}
    }
}
void Audio::stop() noexcept { stopping_ = true; wake_.notify_all(); }
void Audio::cleanup() {
    std::lock_guard lock(control_); stop();
    if (worker_.joinable()) worker_.join();
    if (device_) { SDL_PauseAudioDevice(device_, 1); SDL_CloseAudioDevice(device_); device_ = 0; }
    if (decoder_) { opus_multistream_decoder_destroy(decoder_); decoder_ = nullptr; }
    if (initialized_) { SDL_QuitSubSystem(SDL_INIT_AUDIO); initialized_ = false; }
    std::lock_guard queue_lock(mutex_); packets_.clear(); ring_.clear(); used_ = read_ = 0; configured_ = false;
}
bool Audio::clean() { std::lock_guard lock(control_); return !configured_ && !worker_.joinable(); }
}
