// SPDX-License-Identifier: AGPL-3.0-only
//! 媒体 v1 公共合同；不创建线程、平台对象或网络连接。
mod backend;
mod capabilities;
mod checks;
mod codec;
mod events;
mod input;
pub mod native;
mod pairing;
mod requests;
pub mod session_log;
mod stream_backend;
mod stream_display;
mod stream_primitives;
mod stream_v2;
mod stream_validation;
mod types;
mod validation;

pub use backend::*;
pub use capabilities::*;
pub use codec::*;
pub use events::*;
pub use input::*;
pub use pairing::*;
pub use requests::*;
pub use stream_backend::*;
pub use stream_display::*;
pub use stream_primitives::*;
pub use stream_v2::*;
pub use types::*;

pub const SCHEMA_VERSION: u32 = 1;
pub const MAX_INPUT_BATCH: usize = 32;
pub const MAX_EVENTS: u32 = 64;
pub const MAX_CONTROL_BYTES: usize = 65_536;
pub const DATAGRAM_HEADER_BYTES: usize = 10;
pub const INITIAL_PACKET_SIZE: u32 = 1024;
pub const SCHEMA_JSON: &str = include_str!("../schema/media-v1.schema.json");
