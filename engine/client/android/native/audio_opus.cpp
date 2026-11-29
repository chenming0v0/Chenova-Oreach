// SPDX-License-Identifier: GPL-3.0-only
// Opus multistream 初始化顺序参考 Moonlight Android moonlight-core/callbacks.c。
#include "android_media.hpp"

namespace oreach::android {
int audio_setup(void* userdata, const oreach_media_audio_format_v1* f, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_AUDIO, [&] {
        auto& o = *static_cast<Owner*>(userdata); std::lock_guard<std::mutex> guard(o.audio_mutex);
        if (!valid(f) || f->channels < 1 || f->channels > 8 || f->streams == 0 || f->coupled_streams > f->streams ||
            f->streams + f->coupled_streams != f->channels ||
            (f->sample_rate != 8000 && f->sample_rate != 12000 && f->sample_rate != 16000 && f->sample_rate != 24000 && f->sample_rate != 48000) ||
            f->samples_per_frame == 0 || f->samples_per_frame > f->sample_rate * 120 / 1000)
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_AUDIO);
        for (uint32_t i = 0; i < f->channels; ++i) if (f->mapping[i] != 255 && f->mapping[i] >= f->channels)
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_AUDIO);
        if (!o.audio_clean) return result(error, OREACH_MEDIA_BUSY, OREACH_MEDIA_STAGE_AUDIO);
        if (o.audio_cancelled) return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_AUDIO);
        o.audio_clean = false; o.audio_stopped = false;
        if (o.muted) return result(error, 0, OREACH_MEDIA_STAGE_AUDIO);
        int opus_error = OPUS_OK;
        o.opus = opus_multistream_decoder_create(f->sample_rate, f->channels, f->streams, f->coupled_streams, f->mapping, &opus_error);
        if (!o.opus || opus_error != OPUS_OK) return result(error, OREACH_MEDIA_AUDIO_UNAVAILABLE, OREACH_MEDIA_STAGE_AUDIO, opus_strerror(opus_error));
        o.channels = f->channels; o.max_samples = f->sample_rate * 120 / 1000;
        o.pcm.resize(o.max_samples * o.channels);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_AUDIO);
        return call_result(o, env, env->CallIntMethod(o.bridge, methods.audio_setup, f->sample_rate, f->channels, f->channel_mask, f->samples_per_frame), true, error);
    });
}
int audio_start(void* userdata, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_AUDIO, [&] {
        auto& o = *static_cast<Owner*>(userdata); std::lock_guard<std::mutex> guard(o.audio_mutex);
        if (o.audio_clean || o.audio_stopped || o.audio_cancelled) return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_AUDIO);
        if (o.muted) return result(error, 0, OREACH_MEDIA_STAGE_AUDIO);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_AUDIO);
        int rc = call_result(o, env, env->CallIntMethod(o.bridge, methods.audio_start), true, error);
        if (o.audio_stopped) { env->CallVoidMethod(o.bridge, methods.audio_stop); exception(env.env); return result(error, OREACH_MEDIA_CANCELLED, OREACH_MEDIA_STAGE_AUDIO); }
        return rc;
    });
}
int audio_submit(void* userdata, const oreach_media_audio_packet_v1* packet, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_AUDIO, [&] {
        auto& o = *static_cast<Owner*>(userdata); std::lock_guard<std::mutex> guard(o.audio_mutex);
        if (o.audio_stopped || o.muted) return result(error, 0, OREACH_MEDIA_STAGE_AUDIO);
        if (!valid(packet) || !same_context(o, packet->context) || !bytes_valid(packet->bytes, 65536) || !o.opus)
            return result(error, OREACH_MEDIA_INVALID_INPUT, OREACH_MEDIA_STAGE_AUDIO);
        int frames = opus_multistream_decode(o.opus, packet->bytes.data, static_cast<opus_int32>(packet->bytes.len), o.pcm.data(), o.max_samples, 0);
        if (frames < 0) return result(error, OREACH_MEDIA_AUDIO_UNAVAILABLE, OREACH_MEDIA_STAGE_AUDIO, opus_strerror(frames));
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_AUDIO);
        jobject data = env->NewDirectByteBuffer(o.pcm.data(), static_cast<jlong>(frames) * o.channels * sizeof(opus_int16));
        if (!data) { exception(env.env); return result(error, OREACH_MEDIA_INTERNAL, OREACH_MEDIA_STAGE_AUDIO); }
        int rc = env->CallIntMethod(o.bridge, methods.audio_submit, data, frames);
        env->DeleteLocalRef(data); return call_result(o, env, rc, true, error);
    });
}
void audio_stop(void* userdata) {
    try { auto& o = *static_cast<Owner*>(userdata); o.audio_cancelled = true; o.audio_stopped = true; Env env(o.vm);
        if (env.env) { env->CallVoidMethod(o.bridge, methods.audio_stop); exception(env.env); }
    } catch (...) { }
}
int audio_cleanup(void* userdata, oreach_media_error_v1* error) {
    return guarded(error, OREACH_MEDIA_STAGE_STOP, [&] {
        auto& o = *static_cast<Owner*>(userdata); audio_stop(userdata); std::lock_guard<std::mutex> guard(o.audio_mutex);
        if (o.audio_clean) return result(error, 0, OREACH_MEDIA_STAGE_STOP);
        Env env(o.vm); if (!env.env) return result(error, OREACH_MEDIA_NATIVE_FAILURE, OREACH_MEDIA_STAGE_STOP);
        int rc = call_result(o, env, env->CallIntMethod(o.bridge, methods.audio_cleanup), true, error);
        if (rc) return rc;
        if (o.opus) { opus_multistream_decoder_destroy(o.opus); o.opus = nullptr; }
        o.pcm.clear(); o.audio_clean = true; return 0;
    });
}
}
