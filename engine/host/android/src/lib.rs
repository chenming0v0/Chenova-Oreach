// SPDX-License-Identifier: AGPL-3.0-only
#![cfg(target_os = "android")]
mod host;
mod native;
mod stream_change;
mod worker;
pub use host::AndroidHostBackend;
