// SPDX-License-Identifier: AGPL-3.0-only
#![cfg(target_os = "android")]
mod host;
mod native;
mod worker;
mod stream_change;
pub use host::AndroidHostBackend;
