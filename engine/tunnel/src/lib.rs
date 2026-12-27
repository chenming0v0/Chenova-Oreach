// SPDX-License-Identifier: AGPL-3.0-only
//! 官方 tsnet 的进程内 C ABI 适配；仅通过用户态网络栈访问 Tailnet。
mod assist;
pub use assist::AssistLink;
mod native;
mod network;
pub use network::{NetworkInterface, NetworkState};
mod session;
mod types;

pub use session::{Cancellation, Listener, Node, Socket, TunnelEngine};
pub use types::{Config, Error, Measurement, Peer, ReadResult, Snapshot, UdpStatistics};

// 旧 core 的能力字段仍表示应用集成状态。集成后改为 TunnelEngine::load 的实际结果。
pub const TAILSCALE_SUPPORTED: bool = false;
pub const TAILSCALE_REASON: &str = "tsnet 实现已提供；应用需加载原生库并接入引擎操作";
pub const ABI_VERSION: u32 = 1;
pub const MAX_IO: usize = 65536;
pub const MAX_DATAGRAM: usize = 65507;
