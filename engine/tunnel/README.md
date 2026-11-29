# mofo-tunnel

引擎的数据面隧道层：直连（Ornova 打洞 / 局域网）与 Tailnet（进程内 tsnet）共用一套接口。

## 能力

- `Tunnel`：本端启动、对端端点解析、停止。
- `PacketIo`：统一的数据报通道（`send_to` / `recv_from` / `local_addr`），
  直连用系统 UDP（`TokioPacketIo`），Tailnet 用用户态 netstack（`TailnetPacketIo`）。
- `TailscaleTunnel`：官方 `tailscale` crate 0.7.1，进程内节点，不依赖系统 Tailscale 客户端、不占系统 VPN 槽位。

## Tailscale 接入

仅 Windows 构建启用（`--features tailscale`）；Android 官方 crate 不支持，走 Ornova 直连。

```rust
use mofo_tunnel::{Tunnel, tailscale::TailscaleTunnel};

let tunnel = TailscaleTunnel::new()
    .with_auth_key("tskey-auth-...")
    .with_state_path("tsrs_keys.json")   // 首次启动自动生成节点密钥
    .with_hostname("mofo-my-pc");

let local = tunnel.start(47833).await?;   // 等待上线（≤60s），返回 tailnet IP:port
let io = tunnel.open_packet_io().await?;  // 交给 session 层收发
```

- `TS_AUTH_KEY` / `TS_HOSTNAME` 环境变量可通过 `TailscaleTunnel::from_env()` 读取。
- 对端地址由信令 / 局域网发现写入：`tunnel.register_peer(fingerprint, addr)`，
  会话层用 `peer_endpoint(fingerprint)` 取回。
- `stop()` 会优雅关闭 Device（5 秒超时）。

## 直连

```rust
use mofo_tunnel::TokioPacketIo;

let io = TokioPacketIo::bind("0.0.0.0:47833".parse()?).await?;
```

## 许可

AGPL-3.0-or-later；`tailscale` 依赖为 BSD-3-Clause，仅作依赖引入。
