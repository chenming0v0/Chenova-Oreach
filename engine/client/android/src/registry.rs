// SPDX-License-Identifier: AGPL-3.0-only
use crate::native::{checked, failure};
use oreach_media_api::{native as n, *};
use std::{mem::size_of, sync::Arc};
pub type AcquireSurface =
    unsafe extern "C" fn(u64, u64, *mut u64, *mut n::PlatformBinding, *mut n::Error) -> i32;
pub type ReleasePin = unsafe extern "C" fn(u64, u64, *mut n::Error) -> i32;
/// 接入 oreach_engine 的同一 registry，不另建 Surface 登记表。
pub struct SurfaceRegistry {
    token: u64,
    acquire: AcquireSurface,
    release: ReleasePin,
}
impl SurfaceRegistry {
    /// # Safety
    /// 函数指针必须来自 token 所属 Engine，且 Engine 存活到所有 owner.close 成功。
    pub unsafe fn new(
        token: u64,
        acquire: AcquireSurface,
        release: ReleasePin,
    ) -> MediaResult<Arc<Self>> {
        if token == 0 {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Registry,
                "platform_token 不能为零",
            ));
        }
        Ok(Arc::new(Self {
            token,
            acquire,
            release,
        }))
    }
    pub(crate) fn acquire(self: &Arc<Self>, surface: SurfaceId) -> MediaResult<PlatformPin> {
        let mut binding: n::PlatformBinding = unsafe { std::mem::zeroed() };
        binding.abi_version = 1;
        binding.struct_size = size_of::<n::PlatformBinding>() as u32;
        let mut id = 0;
        checked(|e| unsafe {
            (self.acquire)(self.token, surface.0.get(), &mut id, &mut binding, e)
        })?;
        Ok(PlatformPin {
            registry: self.clone(),
            id,
            binding,
        })
    }
}
pub(crate) struct PlatformPin {
    registry: Arc<SurfaceRegistry>,
    id: u64,
    pub binding: n::PlatformBinding,
}
// JavaVM/GlobalRef 可供已 attach 线程使用；引用只由 registry 回收。
unsafe impl Send for PlatformPin {}
unsafe impl Sync for PlatformPin {}
impl PlatformPin {
    pub fn release(&mut self) -> MediaResult<()> {
        if self.id != 0 {
            checked(|e| unsafe { (self.registry.release)(self.registry.token, self.id, e) })?;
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
