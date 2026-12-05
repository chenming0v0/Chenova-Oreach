// SPDX-License-Identifier: AGPL-3.0-only
mod admin;
mod process;
pub(super) use process::Lease;
#[cfg(test)]
mod tests;

use crate::EngineError;
use oreach_media_api::MediaErrorCode;
use serde_json::Value;
use std::{
    fs,
    path::{Path, PathBuf},
    time::Duration,
};

pub(super) fn failure(code: MediaErrorCode, detail: &str) -> EngineError {
    super::error(code, detail)
}

#[derive(Clone)]
pub(super) struct Package {
    install_root: PathBuf,
    asset_root: PathBuf,
    helper: PathBuf,
    driver: PathBuf,
    private: PathBuf,
}
impl Package {
    pub(super) fn new(install_root: &Path, data_root: &Path) -> Result<Self, EngineError> {
        let root = install_root
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Io, "Windows 安装根不可用"))?;
        let data = data_root
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Io, "Windows 应用数据根不可用"))?;
        let asset_root = root.join("resources/media/virtual-display");
        let private = data.join("media/virtual-display");
        fs::create_dir_all(&private)
            .map_err(|_| failure(MediaErrorCode::Io, "无法创建副屏私有恢复目录"))?;
        let private = private
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Io, "副屏恢复目录不可用"))?;
        if !private.starts_with(&data) {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                "副屏恢复目录必须位于当前用户私有数据根内",
            ));
        }
        Ok(Self {
            install_root: root,
            helper: asset_root.join("oreach-vdd.exe"),
            driver: asset_root.join("official-driver"),
            asset_root,
            private,
        })
    }
    pub(super) fn verify_helper(&self) -> Result<(), EngineError> {
        self.verified_helper().map(|_| ())
    }
    pub(super) fn verified_helper(&self) -> Result<PathBuf, EngineError> {
        let root = self.asset_root.canonicalize().map_err(|_| {
            failure(
                MediaErrorCode::Unsupported,
                "安装包没有副屏组件；需随包提供已验签 helper 与驱动",
            )
        })?;
        let helper = self
            .helper
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "安装包缺少副屏 helper"))?;
        if !helper.starts_with(&root) || !helper.is_file() {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                "副屏 helper 路径不属于当前安装包",
            ));
        }
        let manifest = root
            .join("signed-assets.json")
            .canonicalize()
            .map_err(|_| {
                failure(
                    MediaErrorCode::Unauthorized,
                    "副屏包缺少构建封存的 signed-assets.json",
                )
            })?;
        if !manifest.starts_with(&root) {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                "副屏资源清单路径不属于当前安装包",
            ));
        }
        let value: Value = serde_json::from_slice(
            &fs::read(manifest).map_err(|_| failure(MediaErrorCode::Io, "读取副屏资源清单失败"))?,
        )
        .map_err(|_| failure(MediaErrorCode::InvalidInput, "副屏资源清单格式错误"))?;
        let size = value["helper_size"].as_u64();
        let signer = value["helper_certificate"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or_else(|| failure(MediaErrorCode::Unauthorized, "副屏资源清单缺少发布方证书"))?;
        if size.is_none() || helper.metadata().ok().map(|m| m.len()) != size {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                "副屏 helper 大小与安装包不符",
            ));
        }
        admin::verify_signature(&helper, Some(signer))?;
        Ok(helper)
    }
    pub(super) fn verify_driver(&self) -> Result<(), EngineError> {
        self.verify_helper()?;
        let root = self.driver.canonicalize().map_err(|_| {
            failure(
                MediaErrorCode::Unsupported,
                "安装包没有固定版本的官方签名副屏驱动",
            )
        })?;
        if !root.starts_with(
            &self
                .asset_root
                .canonicalize()
                .map_err(|_| failure(MediaErrorCode::Unsupported, "副屏资源根不可用"))?,
        ) {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                "副屏驱动路径不属于当前安装包",
            ));
        }
        self.verify_driver_package()
    }
    pub(super) fn recover(&self) -> Result<(), EngineError> {
        self.recover_topology()
    }
    pub(super) fn start_lease(
        &self,
        width: u32,
        height: u32,
        hz: u32,
        check: impl FnMut() -> Result<(), EngineError>,
    ) -> Result<process::Lease, EngineError> {
        process::Lease::start(self.clone(), width, height, hz, false, check)
    }
    pub(super) fn start_super_screen(
        &self,
        width: u32,
        height: u32,
        hz: u32,
        check: impl FnMut() -> Result<(), EngineError>,
    ) -> Result<process::Lease, EngineError> {
        process::Lease::start(self.clone(), width, height, hz, true, check)
    }
}
