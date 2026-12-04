// SPDX-License-Identifier: AGPL-3.0-only
use serde::Serialize;

/// Android 壳从 NetworkInterface 和 ConnectivityManager 提供真实快照。
#[derive(Serialize)]
pub struct NetworkState {
    pub default_interface: String,
    pub default_gateway: String,
    pub interfaces: Vec<NetworkInterface>,
}
#[derive(Serialize)]
pub struct NetworkInterface {
    pub index: u32,
    pub mtu: u32,
    pub name: String,
    pub up: bool,
    pub loopback: bool,
    pub multicast: bool,
    pub point_to_point: bool,
    /// 含前缀长度的地址，例如 192.168.1.20/24；IPv6 不含 zone 后缀。
    pub addresses: Vec<String>,
}
