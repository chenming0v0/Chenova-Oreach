// SPDX-License-Identifier: AGPL-3.0-only
//! GameStream 六通道本地代理；管理器负责提供业务授权与两端同 base 的 offer。
mod control;
mod error;
mod limits;
mod ports;
mod quic;
mod route;
mod runtime;
mod stream_epoch;
mod tailnet;
mod tcp_proxy;
mod udp_proxy;
mod video_queue;

pub use limits::{DatagramRequirements, MtuPlan, RouteStatistics};
pub use ports::{default_endpoint, DEFAULT_BASE_PORT};
pub use route::GameStreamProxy;
pub use stream_epoch::{RouteEpochEvents, RouteStreamConfig};
pub use tailnet::TailnetBinding;
pub use video_queue::TailnetVideoCounters;

#[cfg(test)]
#[path = "../../../tests/media/transport/unit.rs"]
mod tests;

#[cfg(test)]
#[path = "../../../tests/media/transport/stream_epoch_codec.rs"]
mod stream_epoch_codec;
