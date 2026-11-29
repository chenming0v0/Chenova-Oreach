// SPDX-License-Identifier: AGPL-3.0-or-later

//! Oreach 引擎 FFI：KMP 与 Rust 引擎之间的唯一跨界层。
//!
//! 通过 UniFFI proc-macro 生成 Kotlin/JVM 绑定，禁止 Kotlin 侧直接接触
//! 流媒体、NDK、Win32 或网络底层。

uniffi::setup_scaffolding!();

pub mod engine;
pub mod error;
pub mod types;

pub use engine::MofoEngine;
pub use error::EngineError;
pub use types::{
    AppInfo, DeviceInfo, EngineConfig, EngineStatus, FrameSink, PairedHostInfo, PendingPairingInfo,
};
