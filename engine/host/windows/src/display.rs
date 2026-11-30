// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::fail;
use oreach_media_api::*;
use std::sync::{OnceLock, RwLock};

static VIRTUAL_DISPLAY_ID: OnceLock<RwLock<Option<String>>> = OnceLock::new();

/// 由同进程受信 helper lease 设置；用真实 GDI ID 标记本次创建的输出。
pub fn set_virtual_display_id(display_id: Option<String>) {
    *VIRTUAL_DISPLAY_ID
        .get_or_init(|| RwLock::new(None))
        .write()
        .unwrap() = display_id;
}
fn is_virtual_display(output: &str) -> bool {
    VIRTUAL_DISPLAY_ID
        .get()
        .and_then(|id| id.read().ok().map(|v| v.as_deref() == Some(output)))
        .unwrap_or(false)
}

#[derive(Clone, Debug)]
pub struct HostDisplay {
    pub info: DisplayInfo,
    pub adapter: String,
    /// Windows GDI 输出名；本模块的上游补丁直接映射到 DXGI 输出。
    pub output: String,
}

#[cfg(windows)]
pub fn enumerate_displays() -> MediaResult<Vec<HostDisplay>> {
    use std::{
        mem::{size_of, zeroed},
        ptr::null,
    };
    use windows_sys::Win32::{Graphics::Gdi::*, UI::HiDpi::*};
    crate::native::normal_desktop()?;
    let mut result = Vec::new();
    unsafe {
        for index in 0..64 {
            let mut device: DISPLAY_DEVICEW = zeroed();
            device.cb = size_of::<DISPLAY_DEVICEW>() as u32;
            if EnumDisplayDevicesW(null(), index, &mut device, 0) == 0 {
                break;
            }
            if device.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP == 0
                || device.StateFlags & DISPLAY_DEVICE_MIRRORING_DRIVER != 0
            {
                continue;
            }
            let mut mode: DEVMODEW = zeroed();
            mode.dmSize = size_of::<DEVMODEW>() as u16;
            if EnumDisplaySettingsExW(
                device.DeviceName.as_ptr(),
                ENUM_CURRENT_SETTINGS,
                &mut mode,
                0,
            ) == 0
                || mode.dmPelsWidth == 0
                || mode.dmPelsHeight == 0
            {
                continue;
            }
            let text = |v: &[u16]| {
                String::from_utf16_lossy(&v[..v.iter().position(|v| *v == 0).unwrap_or(v.len())])
            };
            let output = text(&device.DeviceName);
            let adapter = text(&device.DeviceString);
            let position = mode.Anonymous1.Anonymous2.dmPosition;
            let monitor = MonitorFromPoint(
                windows_sys::Win32::Foundation::POINT {
                    x: position.x,
                    y: position.y,
                },
                MONITOR_DEFAULTTONULL,
            );
            let (mut dx, mut dy) = (96, 96);
            if !monitor.is_null() {
                GetDpiForMonitor(monitor, MDT_EFFECTIVE_DPI, &mut dx, &mut dy);
            }
            result.push(HostDisplay {
                info: DisplayInfo {
                    display_id: output.clone(),
                    name: format!("{adapter} · {output}"),
                    x: position.x,
                    y: position.y,
                    width: mode.dmPelsWidth,
                    height: mode.dmPelsHeight,
                    rotation_degrees: mode.Anonymous1.Anonymous2.dmDisplayOrientation * 90,
                    scale_milli: dx * 1000 / 96,
                    virtual_display: is_virtual_display(&output),
                    input_mappable: true,
                },
                adapter,
                output,
            });
        }
    }
    if result.is_empty() {
        return Err(fail(
            MediaErrorCode::CaptureUnavailable,
            MediaStage::HostPrepare,
            "没有活动显示输出；需要物理显示器或已安装签名驱动的虚拟屏",
        ));
    }
    Ok(result)
}
#[cfg(not(windows))]
pub fn enumerate_displays() -> MediaResult<Vec<HostDisplay>> {
    Err(fail(
        MediaErrorCode::Unsupported,
        MediaStage::HostPrepare,
        "Windows host 仅支持 Windows 交互桌面",
    ))
}

pub(crate) fn select(id: &str) -> MediaResult<HostDisplay> {
    enumerate_displays()?
        .into_iter()
        .find(|v| v.info.display_id == id)
        .ok_or_else(|| {
            fail(
                MediaErrorCode::CaptureUnavailable,
                MediaStage::HostPrepare,
                "所选显示输出已断开或不存在",
            )
        })
}
