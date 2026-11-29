// SPDX-License-Identifier: AGPL-3.0-or-later

//! 会话握手对接点。
//!
//! 局域网发现拿到对端地址后，不经信令与打洞，直接进入 Ornova 握手第 4 步：
//! `HELLO -> HELLO_ACK -> KX -> KX_CONFIRM`。M1 只定义挂起会话的数据结构，
//! 真实握手 M2 接入 Ornova 的会话 API。

use std::net::SocketAddr;

/// 待建立的会话（已发现地址、尚未握手）。
#[derive(Debug, Clone)]
pub struct PendingSession {
    pub fingerprint: String,
    pub addr: SocketAddr,
}
