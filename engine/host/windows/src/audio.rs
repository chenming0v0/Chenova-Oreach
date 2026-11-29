// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::fail;
use oreach_media_api::*;
use windows::Win32::{Media::Audio::*, System::Com::*};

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
        let result = (|| -> windows::core::Result<()> {
            let enumerator: IMMDeviceEnumerator =
                CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
            let device = enumerator.GetDefaultAudioEndpoint(eRender, eConsole)?;
            let client: IAudioClient = device.Activate(CLSCTX_ALL, None)?;
            let format = client.GetMixFormat()?;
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
            client.Start()?;
            client.Stop()?;
            Ok(())
        })();
        CoUninitialize();
        result.map_err(|source| {
            let mut error = fail(
                MediaErrorCode::AudioUnavailable,
                MediaStage::Audio,
                "默认 WASAPI 系统音频端点不可捕获，可选择静音共享",
            );
            error.upstream_code = Some(source.code().0);
            error
        })?;
    }
    Ok(AudioCapabilities {
        playback: false,
        system_capture: true,
        modes: vec![AudioMode::Muted, AudioMode::Stereo],
        sample_rates: vec![48000],
    })
}
