// SPDX-License-Identifier: AGPL-3.0-only
use crate::{types::Request, Error, ABI_VERSION};
use libloading::Library;
use serde::de::DeserializeOwned;
use serde::Deserialize;
use std::{
    ffi::{c_char, CStr},
    mem::ManuallyDrop,
    path::{Path, PathBuf},
    sync::{Arc, Mutex, OnceLock},
};
use zeroize::Zeroizing;

type Call = unsafe extern "C" fn(*const c_char, usize) -> *mut c_char;
type Free = unsafe extern "C" fn(*mut c_char);
type Close = unsafe extern "C" fn(u64);
type Read = unsafe extern "C" fn(u64, *mut u8, usize, u32, u64) -> *mut c_char;
type ShutdownWrite = unsafe extern "C" fn(u64, u32, u64) -> *mut c_char;
type Write =
    unsafe extern "C" fn(u64, *const u8, usize, *const c_char, usize, u32, u64) -> *mut c_char;

pub(crate) struct Native {
    // Go 运行时含有进程级线程，不能 dlclose/FreeLibrary。整个进程只加载一个绝对路径。
    _library: ManuallyDrop<Library>,
    path: PathBuf,
    call: Call,
    free: Free,
    close: Close,
    pub read: Read,
    pub write: Write,
    pub shutdown_write: Option<ShutdownWrite>,
}
static LIBRARY: OnceLock<Mutex<Option<Arc<Native>>>> = OnceLock::new();

impl Native {
    pub fn load(path: &Path) -> Result<Arc<Self>, Error> {
        if !path.is_absolute() {
            return Err(Error::local(
                "invalid_path",
                "原生库必须使用可信应用目录的绝对路径",
            ));
        }
        let path = path
            .canonicalize()
            .map_err(|_| Error::local("library_missing", "tsnet 原生库不存在"))?;
        let mut slot = LIBRARY
            .get_or_init(|| Mutex::new(None))
            .lock()
            .map_err(|_| Error::local("internal", "原生库状态锁不可用"))?;
        if let Some(existing) = slot.as_ref() {
            if existing.path != path {
                return Err(Error::local(
                    "already_loaded",
                    "本进程已经加载另一份 tsnet 库",
                ));
            }
            return Ok(existing.clone());
        }
        // 安全：调用者提供随应用分发的可信库；所有符号均为固定宽度 C ABI。
        let library = ManuallyDrop::new(
            unsafe { Library::new(&path) }
                .map_err(|_| Error::local("library_load_failed", "tsnet 原生库加载失败"))?,
        );
        unsafe {
            let version = *library
                .get::<unsafe extern "C" fn() -> u32>(b"oreach_tsnet_abi_version\0")
                .map_err(|_| Error::local("abi_mismatch", "tsnet ABI 符号缺失"))?;
            if version() != ABI_VERSION {
                return Err(Error::local("abi_mismatch", "tsnet ABI 版本不匹配"));
            }
            macro_rules! symbol {
                ($name:literal, $ty:ty) => {
                    *library
                        .get::<$ty>(concat!($name, "\0").as_bytes())
                        .map_err(|_| Error::local("abi_mismatch", "tsnet ABI 符号缺失"))?
                };
            }
            let native = Arc::new(Self {
                path,
                call: symbol!("oreach_tsnet_call", Call),
                free: symbol!("oreach_tsnet_free", Free),
                close: symbol!("oreach_tsnet_close", Close),
                read: symbol!("oreach_tsnet_read", Read),
                write: symbol!("oreach_tsnet_write", Write),
                // ABI v1旧库仍可加载；只有新功能调用明确报告缺失。
                shutdown_write: library
                    .get::<ShutdownWrite>(b"oreach_tsnet_shutdown_write\0")
                    .ok()
                    .map(|symbol| *symbol),
                _library: library,
            });
            *slot = Some(native.clone());
            Ok(native)
        }
    }
    pub fn call<T: DeserializeOwned>(&self, request: &Request<'_>) -> Result<T, Error> {
        let input = Zeroizing::new(
            serde_json::to_vec(request)
                .map_err(|_| Error::local("invalid_request", "请求无法序列化"))?,
        );
        let out = unsafe { (self.call)(input.as_ptr().cast(), input.len()) };
        self.decode(out)
    }
    pub fn decode<T: DeserializeOwned>(&self, out: *mut c_char) -> Result<T, Error> {
        if out.is_null() {
            return Err(Error::local("allocation_failed", "原生响应分配失败"));
        }
        #[derive(Deserialize)]
        struct Envelope {
            ok: bool,
            result: Option<serde_json::Value>,
            error: Option<Error>,
        }
        // 安全：库返回以 NUL 结尾的已分配字符串，复制后立即交还同一库释放。
        let bytes = unsafe { CStr::from_ptr(out).to_bytes().to_vec() };
        unsafe { (self.free)(out) };
        let response: Envelope = serde_json::from_slice(&bytes)
            .map_err(|_| Error::local("abi_response", "原生响应格式无效"))?;
        if !response.ok {
            let mut error = response
                .error
                .unwrap_or_else(|| Error::local("native", "隧道调用失败"));
            error.transferred = response
                .result
                .as_ref()
                .and_then(|v| v.get("count"))
                .and_then(|v| v.as_u64())
                .unwrap_or(0) as usize;
            return Err(error);
        }
        serde_json::from_value(response.result.unwrap_or(serde_json::Value::Null))
            .map_err(|_| Error::local("abi_response", "原生响应字段无效"))
    }
}
pub(crate) struct Handle {
    pub native: Arc<Native>,
    pub id: u64,
}
impl Drop for Handle {
    fn drop(&mut self) {
        unsafe { (self.native.close)(self.id) };
    }
}
