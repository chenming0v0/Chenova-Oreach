# SPDX-License-Identifier: AGPL-3.0-only
"""云端音频证据：系统播放随机测试音，旁路观察真实协议Opus并检验频谱。"""
import array
import ctypes as C
import math
from pathlib import Path
import secrets
import wave
from source_lock import dump


def write_wave(path, samples, rate=48000):
    pcm = array.array('h', [max(-32768, min(32767, int(x * 32767))) for x in samples])
    with wave.open(str(path), 'wb') as out:
        out.setnchannels(1); out.setsampwidth(2); out.setframerate(rate); out.writeframes(pcm.tobytes())


def tone(path):
    frequency = secrets.choice([431, 587, 733, 887, 1031])
    write_wave(path, [0.04 * math.sin(2 * math.pi * frequency * i / 48000) for i in range(48000)])
    return frequency


def analyze(samples, frequency, rate):
    if rate <= 0 or len(samples) < rate * 2:
        raise ValueError('真实系统采集的音频不足两秒')
    # 忽略建流启动瞬间，以实际解码的下一秒采样检验随机测试音。
    window = samples[rate:rate * 2]
    energy = sum(x * x for x in window)
    c = sum(x * math.cos(2 * math.pi * frequency * i / rate) for i, x in enumerate(window))
    s = sum(x * math.sin(2 * math.pi * frequency * i / rate) for i, x in enumerate(window))
    rms = math.sqrt(energy / len(window))
    ratio = 2 * (c*c + s*s) / (len(window) * energy) if energy else 0
    if rms < 0.0005 or ratio < 0.05:
        raise ValueError(f'真实音频缺少随机测试音：rms={rms}, tone_ratio={ratio}')
    return {'rms': rms, 'tone_energy_ratio': ratio, 'frequency_hz': frequency,
            'sample_rate': rate, 'decoded_samples_observed': len(samples)}


def install_probe(opus_path, output, frequency):
    import live_sinks
    from native_client import AudioSink, ASETUP, ASUBMIT
    opus = C.CDLL(str(opus_path))
    opus.opus_multistream_decoder_create.argtypes = [C.c_int, C.c_int, C.c_int, C.c_int, C.POINTER(C.c_ubyte), C.POINTER(C.c_int)]
    opus.opus_multistream_decoder_create.restype = C.c_void_p
    opus.opus_multistream_decode_float.argtypes = [C.c_void_p, C.c_void_p, C.c_int, C.POINTER(C.c_float), C.c_int, C.c_int]
    opus.opus_multistream_decode_float.restype = C.c_int
    opus.opus_multistream_decoder_destroy.argtypes = [C.c_void_p]
    original = live_sinks.LiveSinks
    records = []

    class ObservedSinks(original):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, **kwargs)
            self.audio_original = AudioSink.from_buffer_copy(self.audio)
            self.decoder, self.samples, self.rate, self.channels = None, [], 0, 0
            self.probe_error = None

            @ASETUP
            def setup(userdata, ptr, error):
                rc = self.audio_original.setup(userdata, ptr, error)
                if rc:
                    return rc
                try:
                    fmt = ptr.contents
                    self.rate, self.channels = fmt.sample_rate, fmt.channels
                    result = C.c_int()
                    self.decoder = opus.opus_multistream_decoder_create(fmt.sample_rate, fmt.channels, fmt.streams,
                                                                       fmt.coupled_streams, fmt.mapping, C.byref(result))
                    if not self.decoder or result.value:
                        raise ValueError('音频观察器无法创建真实Opus解码器')
                    return 0
                except Exception as failure:
                    self.probe_error = str(failure)
                    return -13

            @ASUBMIT
            def submit(userdata, ptr, error):
                rc = self.audio_original.submit(userdata, ptr, error)
                if rc:
                    return rc
                try:
                    packet = ptr.contents.bytes
                    decoded = (C.c_float * (5760 * self.channels))()
                    count = opus.opus_multistream_decode_float(self.decoder, packet.data, packet.len, decoded, 5760, 0)
                    if count < 0:
                        raise ValueError(f'真实Opus数据解码失败：{count}')
                    if len(self.samples) < self.rate * 8:
                        self.samples.extend(decoded[i * self.channels] for i in range(count))
                    return 0
                except Exception as failure:
                    self.probe_error = str(failure)
                    return -13
            self.probe_callbacks = [setup, submit]
            self.audio.setup, self.audio.submit = setup, submit

        def close(self):
            if not self.handle.value:
                return
            super().close()
            try:
                if self.probe_error:
                    raise ValueError(self.probe_error)
                record = analyze(self.samples, frequency, self.rate)
                if not self.played:
                    raise ValueError('SDL设备未消费媒体采样')
                record.update(audio_frames_played=self.played, round=len(records)+1, status='passed')
                records.append(record)
                write_wave(output / f'received-audio-{len(records)}.wav', self.samples, self.rate)
                dump(output / 'audio-evidence.json', {'kind': 'system-tone-through-sunshine-opus', 'rounds': records})
            finally:
                if self.decoder:
                    opus.opus_multistream_decoder_destroy(self.decoder)
                    self.decoder = None
    live_sinks.LiveSinks = ObservedSinks
    return records
