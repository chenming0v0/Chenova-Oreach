// SPDX-License-Identifier: AGPL-3.0-only
//! 媒体 v1 公共合同；不创建线程、平台对象或网络连接。
mod backend;
mod capabilities;
mod events;
mod input;
mod pairing;
mod requests;
mod types;
mod validation;
mod checks;
pub mod native;

pub use backend::*;
pub use capabilities::*;
pub use events::*;
pub use input::*;
pub use pairing::*;
pub use requests::*;
pub use types::*;

pub const SCHEMA_VERSION: u32 = 1;
pub const MAX_INPUT_BATCH: usize = 32;
pub const MAX_EVENTS: u32 = 64;
pub const MAX_CONTROL_BYTES: usize = 65_536;
pub const DATAGRAM_HEADER_BYTES: usize = 10;
pub const INITIAL_PACKET_SIZE: u32 = 1024;
pub const SCHEMA_JSON: &str = include_str!("../schema/media-v1.schema.json");
