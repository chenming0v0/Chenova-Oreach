# 更新记录 / Changelog

遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### Added
- 仓库立项与目录骨架：`app/src/{common,android,desktop}`、`engine/{ffi,client,host}`、`virtual-display`。
- AGPL-3.0 许可证。
- 隧道模块 `engine/tunnel`：Tailscale 以 tsnet 方式进程内嵌入，不占用系统 VPN 槽位。
- 安全定案：强制 HTTPS + 自签名证书指纹钉扎；登录页「高级」支持添加自有服务器（URL + 凭据），多配置档，凭据存 Keystore/DPAPI。
- 首次连接（TOFU）与指纹轮换：自签名服务器首次连接弹指纹确认（对照 TUI 输出核对）；指纹变更时要求重新确认，防静默替换。

### Notes
- 尚未开始编码；技术栈与平台切分原则见大仓库 PLAN.md。
