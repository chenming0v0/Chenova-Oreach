// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::fail;
use oreach_media_api::*;
use windows::Win32::{Media::Audio::*, System::Com::*};

pub(crate) fn muted_capabilities() -> AudioCapabilities {
    AudioCapabilities {
        playback: false,
        system_capture: false,
        modes: vec![AudioMode::Muted],
        sample_rates: vec![],
    }
}

/// 在当前线程短暂打开真实 WASAPI loopback，确认系统音频端点可初始化。
/// 只报告可用能力；实际采样仍由 Sunshine 捕获，不能据此增加采样统计。
pub(crate) fn probe() -> MediaResult<AudioCapabilities> {
    unsafe {
        let init = CoInitializeEx(None, COINIT_MULTITHREADED);
        if init.is_err() {
            let mut error = fail(
                MediaErrorCode::AudioUnavailable,
                MediaStage::Audio,
                "初始化音频 COM 上下文失败",
            );
            error.upstream_code = Some(init.0);
            return Err(error);
        }
        let result = (|| -> windows::core::Result<bool> {
            let enumerator: IMMDeviceEnumerator =
                CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
            let device = enumerator.GetDefaultAudioEndpoint(eRender, eMultimedia)?;
            let client: IAudioClient = device.Activate(CLSCTX_ALL, None)?;
            let format = client.GetMixFormat()?;
            if format.is_null() {
                return Err(windows::core::Error::new(
                    windows::Win32::Foundation::E_FAIL,
                    "WASAPI GetMixFormat 返回空指针",
                ));
            }
            let stereo = (*format).nChannels >= 2;
            let initialized = client.Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_LOOPBACK,
                1_000_000,
                0,
                format,
                None,
            );
            CoTaskMemFree(Some(format.cast()));
            initialized?;
            let _capture: IAudioCaptureClient = client.GetService()?;
            client.Start()?;
            client.Stop()?;
            Ok(stereo)
        })();
        CoUninitialize();
        let stereo = result.map_err(|source| {
            let mut error = fail(
                MediaErrorCode::AudioUnavailable,
                MediaStage::Audio,
                "默认 WASAPI 系统音频端点不可捕获，可选择静音共享",
            );
            error.upstream_code = Some(source.code().0);
            error
        })?;
        if !stereo {
            return Err(fail(
                MediaErrorCode::AudioUnavailable,
                MediaStage::Audio,
                "默认 WASAPI 混音格式不支持双声道系统采集",
            ));
        }
    }
    Ok(AudioCapabilities {
        playback: false,
        system_capture: true,
        modes: vec![AudioMode::Muted, AudioMode::Stereo],
        sample_rates: vec![48000],
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        slice, thread,
        time::{Duration, Instant},
    };
    use windows::core::PCWSTR;

    const TONE_RATE: u32 = 48_000;
    const TONE_MS: u32 = 2_000;
    const CHIP_MS: u32 = 40;
    const TARGET_HZ: f64 = 440.0;
    const FREQUENCY_TOLERANCE_HZ: f64 = 2.0;
    const FREQUENCY_STEP_HZ: f64 = 0.5;
    const FREQUENCY_REFINE_STEP_HZ: f64 = 0.05;
    const FREQUENCY_SEARCH_RADIUS_HZ: f64 = 3.0;
    const MIN_AMPLITUDE: f64 = 0.01;
    const MIN_SNR_DB: f64 = 8.0;
    const MIN_CORRELATION: f64 = 0.92;
    const ENVELOPE: &[u8] = b"11010011100010110101110010000101101001110100101101";
    const PCM_SUBFORMAT: [u8; 16] = [1, 0, 0, 0, 0, 0, 16, 0, 128, 0, 0, 170, 0, 56, 155, 113];
    const FLOAT_SUBFORMAT: [u8; 16] = [3, 0, 0, 0, 0, 0, 16, 0, 128, 0, 0, 170, 0, 56, 155, 113];

    struct ComApartment;

    impl Drop for ComApartment {
        fn drop(&mut self) {
            unsafe { CoUninitialize() };
        }
    }

    struct StopTestTone;

    impl Drop for StopTestTone {
        fn drop(&mut self) {
            unsafe { PlaySoundW(PCWSTR::null(), None, SND_PURGE) };
        }
    }

    #[derive(Clone, Copy)]
    enum Encoding {
        Pcm,
        Float,
    }

    #[derive(Clone, Copy)]
    struct MixFormat {
        channels: u16,
        sample_rate: u32,
        block_align: usize,
        bits: u16,
        encoding: Encoding,
    }

    impl MixFormat {
        fn name(self) -> &'static str {
            match (self.encoding, self.bits) {
                (Encoding::Pcm, 8) => "pcm-u8",
                (Encoding::Pcm, 16) => "pcm-s16",
                (Encoding::Pcm, 24) => "pcm-s24",
                (Encoding::Pcm, 32) => "pcm-s32",
                (Encoding::Float, 32) => "ieee-float32",
                (Encoding::Float, 64) => "ieee-float64",
                _ => "unsupported",
            }
        }

        fn sample_bytes(self) -> usize {
            (usize::from(self.bits) + 7) / 8
        }
    }

    #[derive(Clone, Copy, Debug)]
    struct Fit {
        amplitude: f64,
        correlation: f64,
        snr_db: f64,
        rms: f64,
    }

    struct Template {
        cosine: Vec<f64>,
        sine: Vec<f64>,
        cc: f64,
        ss: f64,
        cs: f64,
    }

    #[derive(Clone, Debug)]
    struct ChannelAnalysis {
        channel: usize,
        accepted: bool,
        frequency_hz: Option<f64>,
        amplitude: f64,
        tone_rms: f64,
        snr_db: f64,
        coded_correlation: f64,
        sample_rms: f64,
        sample_peak: f64,
    }

    struct Recording {
        channels: u16,
        sample_rate: u32,
        frames: u64,
        nonzero_packets: u64,
        mix_format: &'static str,
        bits: u16,
        channel_samples: Vec<Vec<f32>>,
    }

    fn mix_format(format: *const WAVEFORMATEX) -> Option<MixFormat> {
        unsafe {
            if format.is_null() {
                return None;
            }
            let bits = (*format).wBitsPerSample;
            let encoding = match (*format).wFormatTag {
                1 => Encoding::Pcm,
                3 => Encoding::Float,
                0xfffe => {
                    if (*format).cbSize < 22 {
                        return None;
                    }
                    let bytes = slice::from_raw_parts(format.cast::<u8>(), 40);
                    let valid_bits = u16::from_le_bytes([bytes[18], bytes[19]]);
                    if valid_bits == 0 || valid_bits > bits {
                        return None;
                    }
                    let subtype = &bytes[24..40];
                    if subtype == PCM_SUBFORMAT.as_slice() {
                        Encoding::Pcm
                    } else if subtype == FLOAT_SUBFORMAT.as_slice() {
                        Encoding::Float
                    } else {
                        return None;
                    }
                }
                _ => return None,
            };
            let supported = matches!(
                (encoding, bits),
                (Encoding::Pcm, 8 | 16 | 24 | 32) | (Encoding::Float, 32 | 64)
            );
            let channels = (*format).nChannels;
            let sample_bytes = (usize::from(bits) + 7) / 8;
            let block_align = usize::from((*format).nBlockAlign);
            if !supported
                || channels == 0
                || (*format).nSamplesPerSec == 0
                || block_align < usize::from(channels) * sample_bytes
            {
                return None;
            }
            Some(MixFormat {
                channels,
                sample_rate: (*format).nSamplesPerSec,
                block_align,
                bits,
                encoding,
            })
        }
    }

    fn decode_sample(bytes: &[u8], format: MixFormat) -> Option<f32> {
        let value = match (format.encoding, format.bits) {
            (Encoding::Pcm, 8) => (f32::from(*bytes.first()?) - 128.0) / 128.0,
            (Encoding::Pcm, 16) => {
                f32::from(i16::from_le_bytes(bytes.get(..2)?.try_into().ok()?)) / 32_768.0
            }
            (Encoding::Pcm, 24) => {
                let raw = i32::from(*bytes.first()?)
                    | (i32::from(*bytes.get(1)?) << 8)
                    | (i32::from(*bytes.get(2)?) << 16);
                ((raw << 8) >> 8) as f32 / 8_388_608.0
            }
            (Encoding::Pcm, 32) => {
                (i32::from_le_bytes(bytes.get(..4)?.try_into().ok()?) as f64 / 2_147_483_648.0)
                    as f32
            }
            (Encoding::Float, 32) => f32::from_le_bytes(bytes.get(..4)?.try_into().ok()?),
            (Encoding::Float, 64) => f64::from_le_bytes(bytes.get(..8)?.try_into().ok()?) as f32,
            _ => return None,
        };
        Some(if value.is_finite() {
            value.clamp(-1.0, 1.0)
        } else {
            0.0
        })
    }

    fn test_tone_wave() -> Vec<u8> {
        const CHANNELS: u16 = 2;
        const ALIGN: u16 = CHANNELS * 2;
        const CHIP_FRAMES: u32 = TONE_RATE * CHIP_MS / 1_000;
        const FRAMES: u32 = CHIP_FRAMES * ENVELOPE.len() as u32;
        let bytes = FRAMES * u32::from(ALIGN);
        let mut wave = Vec::with_capacity((44 + bytes) as usize);
        wave.extend_from_slice(b"RIFF");
        wave.extend_from_slice(&(36 + bytes).to_le_bytes());
        wave.extend_from_slice(b"WAVEfmt ");
        wave.extend_from_slice(&16u32.to_le_bytes());
        wave.extend_from_slice(&1u16.to_le_bytes());
        wave.extend_from_slice(&CHANNELS.to_le_bytes());
        wave.extend_from_slice(&TONE_RATE.to_le_bytes());
        wave.extend_from_slice(&(TONE_RATE * u32::from(ALIGN)).to_le_bytes());
        wave.extend_from_slice(&ALIGN.to_le_bytes());
        wave.extend_from_slice(&16u16.to_le_bytes());
        wave.extend_from_slice(b"data");
        wave.extend_from_slice(&bytes.to_le_bytes());
        for frame in 0..FRAMES {
            let chip = (frame / CHIP_FRAMES) as usize;
            let gain = if ENVELOPE[chip] == b'1' {
                12_000.0
            } else {
                1_800.0
            };
            let phase = f64::from(frame) * TARGET_HZ * std::f64::consts::TAU / f64::from(TONE_RATE);
            let sample = (phase.sin() * gain) as i16;
            wave.extend_from_slice(&sample.to_le_bytes());
            wave.extend_from_slice(&sample.to_le_bytes());
        }
        wave
    }

    fn decimate(samples: &[f32], stride: usize) -> Vec<f64> {
        samples
            .chunks(stride)
            .map(|block| {
                block.iter().map(|value| f64::from(*value)).sum::<f64>() / block.len() as f64
            })
            .collect()
    }

    fn make_template(sample_rate: u32, stride: usize, frequency_hz: f64) -> Template {
        let source_frames = (u64::from(sample_rate) * u64::from(TONE_MS) / 1_000) as usize;
        let mut cosine = Vec::with_capacity((source_frames + stride - 1) / stride);
        let mut sine = Vec::with_capacity(cosine.capacity());
        for start in (0..source_frames).step_by(stride) {
            let end = (start + stride).min(source_frames);
            let mut c = 0.0;
            let mut s = 0.0;
            for frame in start..end {
                let chip = ((frame as u64 * 1_000) / (u64::from(sample_rate) * u64::from(CHIP_MS)))
                    as usize;
                let envelope = if ENVELOPE[chip] == b'1' { 1.0 } else { 0.15 };
                let phase =
                    frame as f64 * frequency_hz * std::f64::consts::TAU / f64::from(sample_rate);
                c += envelope * phase.cos();
                s += envelope * phase.sin();
            }
            let count = (end - start) as f64;
            cosine.push(c / count);
            sine.push(s / count);
        }
        let cc = cosine.iter().map(|value| value * value).sum();
        let ss = sine.iter().map(|value| value * value).sum();
        let cs = cosine.iter().zip(&sine).map(|(c, s)| c * s).sum();
        Template {
            cosine,
            sine,
            cc,
            ss,
            cs,
        }
    }

    fn fit_at(samples: &[f64], offset: usize, template: &Template) -> Option<Fit> {
        let window = samples.get(offset..offset + template.cosine.len())?;
        let mut yc = 0.0;
        let mut ys = 0.0;
        let mut energy = 0.0;
        for ((sample, cosine), sine) in window.iter().zip(&template.cosine).zip(&template.sine) {
            yc += sample * cosine;
            ys += sample * sine;
            energy += sample * sample;
        }
        if energy < 1e-12 {
            return None;
        }
        let determinant = template.cc * template.ss - template.cs * template.cs;
        if determinant <= 1e-12 {
            return None;
        }
        let cosine = (yc * template.ss - ys * template.cs) / determinant;
        let sine = (ys * template.cc - yc * template.cs) / determinant;
        let explained = (cosine * yc + sine * ys).clamp(0.0, energy);
        let rms = (explained / window.len() as f64).sqrt();
        let residual_rms = ((energy - explained).max(0.0) / window.len() as f64).sqrt();
        let snr_db = if residual_rms > 1e-9 {
            (20.0 * (rms / residual_rms).log10()).clamp(-120.0, 120.0)
        } else {
            120.0
        };
        Some(Fit {
            amplitude: cosine.hypot(sine),
            correlation: (explained / energy).sqrt().clamp(0.0, 1.0),
            snr_db,
            rms,
        })
    }

    fn rejected(channel: usize, sample_rms: f64, sample_peak: f64) -> ChannelAnalysis {
        ChannelAnalysis {
            channel,
            accepted: false,
            frequency_hz: None,
            amplitude: 0.0,
            tone_rms: 0.0,
            snr_db: 0.0,
            coded_correlation: 0.0,
            sample_rms,
            sample_peak,
        }
    }

    fn analyze_channel(samples: &[f32], sample_rate: u32, channel: usize) -> ChannelAnalysis {
        let sample_energy = samples
            .iter()
            .map(|value| f64::from(*value).powi(2))
            .sum::<f64>();
        let sample_rms = if samples.is_empty() {
            0.0
        } else {
            (sample_energy / samples.len() as f64).sqrt()
        };
        let sample_peak = samples
            .iter()
            .map(|value| f64::from(value.abs()))
            .fold(0.0, f64::max);
        if sample_rate < 8_000 || sample_peak < MIN_AMPLITUDE / 2.0 {
            return rejected(channel, sample_rms, sample_peak);
        }

        let stride = (sample_rate / 8_000).max(1) as usize;
        let effective_rate = sample_rate as usize / stride;
        let samples = decimate(samples, stride);
        let steps = (FREQUENCY_SEARCH_RADIUS_HZ * 2.0 / FREQUENCY_STEP_HZ) as usize;
        let frequencies = (0..=steps)
            .map(|index| TARGET_HZ - FREQUENCY_SEARCH_RADIUS_HZ + index as f64 * FREQUENCY_STEP_HZ);
        let mut best: Option<(f64, usize, Fit)> = None;
        for frequency in frequencies {
            let template = make_template(sample_rate, stride, frequency);
            if samples.len() < template.cosine.len() {
                continue;
            }
            let last_offset = samples.len() - template.cosine.len();
            let offset_step = (effective_rate / 200).max(1);
            for offset in (0..=last_offset).step_by(offset_step) {
                if let Some(fit) = fit_at(&samples, offset, &template) {
                    if best
                        .map(|(_, _, current)| fit.correlation > current.correlation)
                        .unwrap_or(true)
                    {
                        best = Some((frequency, offset, fit));
                    }
                }
            }
        }
        let Some((coarse_frequency, offset, _)) = best else {
            return rejected(channel, sample_rms, sample_peak);
        };
        let refine_steps = (2.0 * FREQUENCY_STEP_HZ / FREQUENCY_REFINE_STEP_HZ) as usize;
        let mut refined: Option<(f64, Fit)> = None;
        for index in 0..=refine_steps {
            let frequency =
                coarse_frequency - FREQUENCY_STEP_HZ + index as f64 * FREQUENCY_REFINE_STEP_HZ;
            let template = make_template(sample_rate, stride, frequency);
            if let Some(fit) = fit_at(&samples, offset, &template) {
                if refined
                    .map(|(_, current)| fit.correlation > current.correlation)
                    .unwrap_or(true)
                {
                    refined = Some((frequency, fit));
                }
            }
        }
        let Some((frequency_hz, fit)) = refined else {
            return rejected(channel, sample_rms, sample_peak);
        };
        let accepted = (frequency_hz - TARGET_HZ).abs() <= FREQUENCY_TOLERANCE_HZ
            && fit.amplitude >= MIN_AMPLITUDE
            && fit.snr_db >= MIN_SNR_DB
            && fit.correlation >= MIN_CORRELATION;
        ChannelAnalysis {
            channel,
            accepted,
            frequency_hz: Some(frequency_hz),
            amplitude: fit.amplitude,
            tone_rms: fit.rms,
            snr_db: fit.snr_db,
            coded_correlation: fit.correlation,
            sample_rms,
            sample_peak,
        }
    }

    fn analyze_recording(recording: &Recording) -> Vec<ChannelAnalysis> {
        recording
            .channel_samples
            .iter()
            .take(2)
            .enumerate()
            .map(|(channel, samples)| analyze_channel(samples, recording.sample_rate, channel))
            .collect()
    }

    fn recording_accepted(recording: &Recording, channels: &[ChannelAnalysis]) -> bool {
        recording.channels >= 2
            && recording.sample_rate > 0
            && recording.frames >= u64::from(recording.sample_rate) * u64::from(TONE_MS) / 1_000
            && channels.len() == 2
            && channels.iter().all(|channel| channel.accepted)
    }

    fn write_evidence(recording: &Recording, channels: &[ChannelAnalysis]) {
        let value = serde_json::json!({
            "status": if recording_accepted(recording, channels) { "passed" } else { "failed" },
            "run_id": std::env::var("GITHUB_RUN_ID").unwrap_or_default(),
            "source_sha": std::env::var("GITHUB_SHA").unwrap_or_default(),
            "endpoint_role": "eMultimedia",
            "mix_format": recording.mix_format,
            "bits_per_sample": recording.bits,
            "sample_rate": recording.sample_rate,
            "channels": recording.channels,
            "captured_frames": recording.frames,
            "nonzero_capture_packets": recording.nonzero_packets,
            "target_hz": TARGET_HZ,
            "frequency_tolerance_hz": FREQUENCY_TOLERANCE_HZ,
            "frequency_search_step_hz": FREQUENCY_STEP_HZ,
            "frequency_refine_step_hz": FREQUENCY_REFINE_STEP_HZ,
            "coded_envelope_chip_ms": CHIP_MS,
            "thresholds": {
                "minimum_peak_amplitude": MIN_AMPLITUDE,
                "minimum_snr_db": MIN_SNR_DB,
                "minimum_coded_waveform_correlation": MIN_CORRELATION,
            },
            "channel_analysis": channels.iter().map(|channel| serde_json::json!({
                "channel": channel.channel,
                "accepted": channel.accepted,
                "frequency_hz": channel.frequency_hz,
                "peak_amplitude": channel.amplitude,
                "tone_rms": channel.tone_rms,
                "snr_db": channel.snr_db,
                "coded_waveform_correlation": channel.coded_correlation,
                "sample_rms": channel.sample_rms,
                "sample_peak_abs": channel.sample_peak,
            })).collect::<Vec<_>>(),
        });
        eprintln!("wasapi_loopback_recording={value}");
        if let Ok(path) = std::env::var("OREACH_WASAPI_EVIDENCE") {
            std::fs::write(
                path,
                serde_json::to_vec_pretty(&value).expect("encode WASAPI evidence"),
            )
            .expect("write WASAPI recording evidence");
        }
    }

    unsafe fn record_loopback_tone() -> windows::core::Result<Recording> {
        CoInitializeEx(None, COINIT_MULTITHREADED)?;
        let _com = ComApartment;
        let enumerator: IMMDeviceEnumerator =
            CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
        let device = enumerator.GetDefaultAudioEndpoint(eRender, eMultimedia)?;
        let client: IAudioClient = device.Activate(CLSCTX_ALL, None)?;
        let format = client.GetMixFormat()?;
        if format.is_null() {
            return Err(windows::core::Error::new(
                    windows::Win32::Foundation::E_FAIL,
                    "WASAPI GetMixFormat 返回空指针",
                ));
        }
        let details = mix_format(format);
        let initialized = client.Initialize(
            AUDCLNT_SHAREMODE_SHARED,
            AUDCLNT_STREAMFLAGS_LOOPBACK,
            1_000_000,
            0,
            format,
            None,
        );
        CoTaskMemFree(Some(format.cast()));
        initialized?;
        let details = details.ok_or_else(windows::core::Error::from_win32)?;
        let capture: IAudioCaptureClient = client.GetService()?;
        client.Start()?;
        let wave = test_tone_wave();
        let _stop_tone = StopTestTone;
        let flags = SND_FLAGS(SND_MEMORY.0 | SND_ASYNC.0 | SND_NODEFAULT.0);
        if !PlaySoundW(PCWSTR(wave.as_ptr().cast()), None, flags).as_bool() {
            return Err(windows::core::Error::new(
                    windows::Win32::Foundation::E_FAIL,
                    "WASAPI GetMixFormat 返回空指针",
                ));
        }

        let count = usize::from(details.channels.min(2));
        let mut recording = Recording {
            channels: details.channels,
            sample_rate: details.sample_rate,
            frames: 0,
            nonzero_packets: 0,
            mix_format: details.name(),
            bits: details.bits,
            channel_samples: (0..count).map(|_| Vec::new()).collect(),
        };
        let deadline = Instant::now() + Duration::from_secs(6);
        let target = u64::from(details.sample_rate) * 3;
        while recording.frames < target && Instant::now() < deadline {
            if capture.GetNextPacketSize()? == 0 {
                thread::sleep(Duration::from_millis(5));
                continue;
            }
            let mut data = std::ptr::null_mut();
            let mut frames = 0u32;
            let mut flags = 0u32;
            capture.GetBuffer(&mut data, &mut frames, &mut flags, None, None)?;
            let silent = flags & AUDCLNT_BUFFERFLAGS_SILENT.0 as u32 != 0;
            if !silent && data.is_null() {
                capture.ReleaseBuffer(frames)?;
                return Err(windows::core::Error::new(
                    windows::Win32::Foundation::E_FAIL,
                    "WASAPI GetMixFormat 返回空指针",
                ));
            }
            let packet = if silent || frames == 0 {
                None
            } else {
                Some(slice::from_raw_parts(
                    data,
                    frames as usize * details.block_align,
                ))
            };
            let mut nonzero = false;
            for frame in 0..frames as usize {
                for channel in 0..count {
                    let sample = if let Some(packet) = packet {
                        let start = frame * details.block_align + channel * details.sample_bytes();
                        decode_sample(&packet[start..start + details.sample_bytes()], details)
                            .ok_or_else(windows::core::Error::from_win32)?
                    } else {
                        0.0
                    };
                    nonzero |= sample != 0.0;
                    recording.channel_samples[channel].push(sample);
                }
            }
            capture.ReleaseBuffer(frames)?;
            recording.frames += u64::from(frames);
            if nonzero {
                recording.nonzero_packets += 1;
            }
        }
        client.Stop()?;
        Ok(recording)
    }

    fn synthetic(rate: u32, frequency: f64, gain: f64, coded: bool) -> Vec<f32> {
        let frames = (u64::from(rate) * u64::from(TONE_MS) / 1_000) as usize;
        let chip_frames = (u64::from(rate) * u64::from(CHIP_MS) / 1_000) as usize;
        (0..frames)
            .map(|frame| {
                let chip = frame / chip_frames;
                let envelope = if coded && ENVELOPE[chip] == b'1' {
                    1.0
                } else if coded {
                    0.15
                } else {
                    1.0
                };
                (gain
                    * envelope
                    * (frame as f64 * frequency * std::f64::consts::TAU / f64::from(rate)).sin())
                    as f32
            })
            .collect()
    }

    #[test]
    fn coded_tone_match_accepts_stereo_and_rejects_silence_unrelated_audio_and_mono() {
        assert_eq!(ENVELOPE.len(), 50);
        let rate = 8_000;
        let left = synthetic(rate, TARGET_HZ, 0.55, true);
        let right = synthetic(rate, TARGET_HZ, 0.35, true);
        let left_fit = analyze_channel(&left, rate, 0);
        let right_fit = analyze_channel(&right, rate, 1);
        assert!(left_fit.accepted, "left channel rejected: {left_fit:?}");
        assert!(right_fit.accepted, "right channel rejected: {right_fit:?}");
        let mut delayed = vec![0.0; (rate * 53 / 1_000) as usize];
        delayed.extend(synthetic(rate, TARGET_HZ, 0.55, true));
        let delayed_fit = analyze_channel(&delayed, rate, 0);
        assert!(
            delayed_fit.accepted,
            "asynchronously started tone rejected: {delayed_fit:?}"
        );

        let silence = vec![0.0; rate as usize * 2];
        assert!(!analyze_channel(&silence, rate, 0).accepted);
        for frequency in [540.0, 1_000.0] {
            let unrelated = analyze_channel(&synthetic(rate, frequency, 0.55, true), rate, 0);
            assert!(
                !unrelated.accepted,
                "{frequency}Hz must be rejected: {unrelated:?}"
            );
        }
        let steady = analyze_channel(&synthetic(rate, TARGET_HZ, 0.55, false), rate, 0);
        assert!(
            !steady.accepted,
            "uncoded 440Hz background must be rejected: {steady:?}"
        );

        let mono = Recording {
            channels: 1,
            sample_rate: rate,
            frames: u64::from(rate) * 2,
            nonzero_packets: 1,
            mix_format: "ieee-float32",
            bits: 32,
            channel_samples: vec![left.clone()],
        };
        assert!(!recording_accepted(&mono, &analyze_recording(&mono)));
        let missing_right = Recording {
            channels: 2,
            sample_rate: rate,
            frames: u64::from(rate) * 2,
            nonzero_packets: 1,
            mix_format: "ieee-float32",
            bits: 32,
            channel_samples: vec![left, silence],
        };
        assert!(!recording_accepted(
            &missing_right,
            &analyze_recording(&missing_right)
        ));
    }

    #[test]
    fn mix_format_decoder_handles_common_float_and_pcm_samples() {
        let format = |encoding, bits| MixFormat {
            channels: 2,
            sample_rate: 48_000,
            block_align: 8,
            bits,
            encoding,
        };
        assert_eq!(decode_sample(&[192], format(Encoding::Pcm, 8)), Some(0.5));
        assert_eq!(
            decode_sample(&[0, 64], format(Encoding::Pcm, 16)),
            Some(0.5)
        );
        assert_eq!(
            decode_sample(&[0, 0, 64], format(Encoding::Pcm, 24)),
            Some(0.5)
        );
        assert_eq!(
            decode_sample(&[0, 0, 0, 64], format(Encoding::Pcm, 32)),
            Some(0.5)
        );
        assert_eq!(
            decode_sample(&0.5f32.to_le_bytes(), format(Encoding::Float, 32)),
            Some(0.5)
        );
        assert_eq!(
            decode_sample(&0.5f64.to_le_bytes(), format(Encoding::Float, 64)),
            Some(0.5)
        );
    }

    #[test]
    #[ignore = "需要 GitHub hosted Windows、真实 WASAPI endpoint 与交互式桌面"]
    fn cloud_wasapi_loopback_records_stereo_test_tone() {
        assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
        assert_eq!(
            std::env::var("RUNNER_ENVIRONMENT").as_deref(),
            Ok("github-hosted")
        );
        assert_ne!(
            std::env::var("COMPUTERNAME")
                .unwrap_or_default()
                .to_lowercase(),
            "hei1491"
        );
        let capabilities = probe().expect("default Windows WASAPI loopback must initialize");
        assert!(capabilities.system_capture);
        assert!(capabilities.modes.contains(&AudioMode::Stereo));
        assert!(capabilities.sample_rates.contains(&48_000));

        let recording = unsafe {
            record_loopback_tone().unwrap_or_else(|error| {
                panic!(
                    "WASAPI loopback recording failed: {error:?} HRESULT=0x{:08x}",
                    error.code().0 as u32
                )
            })
        };
        let analysis = analyze_recording(&recording);
        write_evidence(&recording, &analysis);
        assert!(
            recording_accepted(&recording, &analysis),
            "real loopback must match the coded 440Hz stimulus on both channels: {analysis:#?}"
        );
    }
}
