// SPDX-License-Identifier: AGPL-3.0-only
//! 进程内隧道的能力边界；后续适配器不得改用系统 VPN 冒充嵌入式实现。
pub const TAILSCALE_SUPPORTED: bool = false;
pub const TAILSCALE_REASON: &str = "进程内 Tailscale 尚未接入，Android 适配尚待完成";
