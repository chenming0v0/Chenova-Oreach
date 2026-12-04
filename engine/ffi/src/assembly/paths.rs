// SPDX-License-Identifier: AGPL-3.0-only
use super::error;
use crate::EngineError;
use oreach_media_api::MediaErrorCode as Code;
use std::{
    ffi::c_void,
    os::windows::ffi::OsStringExt,
    path::{Path, PathBuf},
};
#[link(name = "kernel32")]
extern "system" {
    fn GetModuleHandleExW(flags: u32, name: *const u16, module: *mut *mut c_void) -> i32;
    fn GetModuleFileNameW(module: *mut c_void, filename: *mut u16, size: u32) -> u32;
}
pub(super) struct Paths {
    pub root: PathBuf,
    pub data: PathBuf,
    pub engine: PathBuf,
    pub client: PathBuf,
    pub sinks: PathBuf,
}
fn absolute(path: &Path) -> Result<PathBuf, EngineError> {
    if !path.is_absolute() {
        return Err(error(Code::InvalidInput, "安装资源必须使用绝对路径"));
    }
    path.canonicalize()
        .map_err(|_| error(Code::Io, "随包媒体资源缺失或不可读取"))
}
impl Paths {
    pub fn new(root: String, data: String, engine: String) -> Result<Self, EngineError> {
        let root = absolute(Path::new(&root))?;
        let data = absolute(Path::new(&data))?;
        let engine = absolute(Path::new(&engine))?;
        if !engine.starts_with(&root) || engine != loaded_engine()? {
            return Err(error(
                Code::Unauthorized,
                "媒体资源必须属于当前已加载引擎的安装目录",
            ));
        }
        let native = engine
            .parent()
            .ok_or_else(|| error(Code::InvalidInput, "引擎目录无效"))?;
        let client = absolute(&native.join("oreach_media_client.dll"))?;
        let sinks = absolute(&native.join("oreach_windows_media.dll"))?;
        if !client.starts_with(&root) || !sinks.starts_with(&root) {
            return Err(error(Code::Unauthorized, "媒体DLL不属于可信安装目录"));
        }
        Ok(Self {
            root,
            data,
            engine,
            client,
            sinks,
        })
    }
}
fn loaded_engine() -> Result<PathBuf, EngineError> {
    let mut module = std::ptr::null_mut();
    let mut name = vec![0u16; 32768];
    unsafe {
        // FROM_ADDRESS | UNCHANGED_REFCOUNT；函数地址只在本机查模块，不跨FFI传递。
        if GetModuleHandleExW(6, loaded_engine as *const () as *const u16, &mut module) == 0 {
            return Err(error(Code::NativeFailure, "无法确定当前引擎安装位置"));
        }
        let count = GetModuleFileNameW(module, name.as_mut_ptr(), name.len() as u32) as usize;
        if count == 0 || count >= name.len() {
            return Err(error(Code::NativeFailure, "当前引擎路径无效"));
        }
        absolute(Path::new(&std::ffi::OsString::from_wide(&name[..count])))
    }
}
