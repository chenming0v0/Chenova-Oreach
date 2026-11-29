// SPDX-License-Identifier: AGPL-3.0-only
use crate::native::{checked, error, symbol};
use libloading::Library;
use oreach_media_api::{native as n, *};
use std::{mem::size_of, path::Path, sync::Arc};

type Acquire =
    unsafe extern "C" fn(u64, u64, *mut u64, *mut n::PlatformBinding, *mut n::Error) -> i32;
type Release = unsafe extern "C" fn(u64, u64, *mut n::Error) -> i32;
pub struct SurfaceRegistry {
    _library: Library,
    token: PlatformToken,
    acquire: Acquire,
    release: Release,
}
impl SurfaceRegistry {
    /// # Safety
    /// engine_path 指向当前 Engine 的可信 DLL，token 来自同一 Engine 的本机 getter。
    pub unsafe fn load(engine_path: &Path, token: PlatformToken) -> MediaResult<Arc<Self>> {
        if !engine_path.is_absolute() {
            return Err(error(
                MediaErrorCode::InvalidInput,
                MediaStage::Registry,
                "Engine DLL 必须使用绝对路径",
            ));
        }
        let library = Library::new(engine_path).map_err(|_| {
            error(
                MediaErrorCode::NativeFailure,
                MediaStage::Registry,
                "Engine registry 加载失败",
            )
        })?;
        Ok(Arc::new(Self {
            token,
            acquire: symbol(&library, b"oreach_media_acquire_surface_v1\0")?,
            release: symbol(&library, b"oreach_media_release_platform_pin_v1\0")?,
            _library: library,
        }))
    }
    pub fn acquire(self: &Arc<Self>, surface: SurfaceId) -> MediaResult<PlatformPin> {
        let mut binding = n::PlatformBinding {
            abi_version: 1,
            struct_size: size_of::<n::PlatformBinding>() as u32,
            kind: 0,
            reserved: 0,
            native_object: std::ptr::null_mut(),
            java_vm: std::ptr::null_mut(),
            java_global_ref: std::ptr::null_mut(),
        };
        let mut id = 0;
        checked(|e| unsafe {
            (self.acquire)(
                self.token.0.get(),
                surface.0.get(),
                &mut id,
                &mut binding,
                e,
            )
        })?;
        Ok(PlatformPin {
            registry: self.clone(),
            id,
            binding,
        })
    }
}
pub struct PlatformPin {
    registry: Arc<SurfaceRegistry>,
    id: u64,
    pub(crate) binding: n::PlatformBinding,
}
// registry 持有 HWND，借用仅供 Windows sink 的专用线程使用。
unsafe impl Send for PlatformPin {}
unsafe impl Sync for PlatformPin {}
impl PlatformPin {
    pub fn release(&mut self) -> MediaResult<()> {
        if self.id != 0 {
            checked(|e| unsafe {
                (self.registry.release)(self.registry.token.0.get(), self.id, e)
            })?;
            self.id = 0;
        }
        Ok(())
    }
}
impl Drop for PlatformPin {
    fn drop(&mut self) {
        let _ = self.release();
    }
}
