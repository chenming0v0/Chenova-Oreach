# 隧道分发声明

本目录薄 C ABI、Rust 适配器和测试由 Chenova-Oreach 提供，采用 AGPL-3.0-only；原文见 `licenses/AGPL-3.0.txt`。

安全传输由官方 `tailscale.com v1.105.0-pre.0.20261118173401-6a92f86aceb2` 的 tsnet、WireGuard、DERP、gVisor netstack 实现。Tailscale 保留原有 BSD-3-Clause 版权及许可，见 `licenses/TAILSCALE-BSD-3-Clause.txt`。Go 1.27.4 运行时许可见 `licenses/GO-BSD-3-Clause.txt`。没有修改上游安全协议或密码实现。

依赖清单固定在 `go.mod`、`go.sum`。完整官方 v1.105.0-pre.0.20261118173401-6a92f86aceb2 模块图用于防止 Windows/Android/testcontrol 交叉平台解析漂移。分发脚本记录模块版本与校验和，并复制已下载模块根目录中的 LICENSE/COPYING/NOTICE/PATENTS 文件。发行方应同时分发 `licenses/`、`modules.json` 和 `tunnel-source.tar.gz`；Rust 包锁文件在云端随产物归档。

本库必须以 `-tags=ts_omit_logtail` 构建，使用官方禁用 logtail 的实现。不开启网络日志上报，不打印 auth key、登录 URL、状态文件或原始上游错误。身份状态文件保存在调用者提供的私有应用目录，不应被日志或产物归档收集。

来源：

- https://github.com/tailscale/tailscale/tree/v1.105.0-pre.0.20261118173401-6a92f86aceb2
- https://github.com/tailscale/tailscale-rs/tree/v0.7.1
- https://github.com/golang/go/tree/go1.27.4

Tailcat v0.8.0 采用 BSD-3-Clause 许可，版权和许可副本见 `licenses/TAILCAT-BSD-3-Clause.txt`。
