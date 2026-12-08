# 更新记录 / Changelog

遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [0.5-beta.1] - 2026-12-08

- 统一简化版本命名为 0.5 Beta 1，Android 版本码提升至 17。
- Android 指针模式缩放时保持鼠标在手机屏幕上的位置，靠近可见区域边缘时带动画面平移。
- 放大后双指滑动仍可滚动；滚动开始后支持剩余一指续滑和另一指反复抬起、落下，切换触屏模式时恢复原始显示并关闭本地缩放。
- 包含 Android、Windows 弱网画面恢复与自适应视频保护更新。

## [0.2.0-control2.1-beta.1] - 2026-12-04

### Fixed
- Windows 被控端连接时自动共享主显示器；找不到主显示器时回退到第一块活动显示器。
- 单显示器连接不再弹出共享显示器选择框。

### Notes
- 超级屏底层实验资产继续保留，工作流和发行包不将其视为可用功能。

## [Unreleased]

### Added
- 仓库立项与目录骨架：`app/src/{common,android,desktop}`、`engine/{ffi,client,host}`、`virtual-display`。
- AGPL-3.0 许可证。
- 隧道模块 `engine/tunnel`：Tailscale 以 tsnet 方式进程内嵌入，不占用系统 VPN 槽位。
- 安全定案：强制 HTTPS + 自签名证书指纹钉扎；登录页「高级」支持添加自有服务器（URL + 凭据），多配置档，凭据存 Keystore/DPAPI。
- 首次连接（TOFU）与指纹轮换：自签名服务器首次连接弹指纹确认（对照 TUI 输出核对）；指纹变更时要求重新确认，防静默替换。

### Notes
- 尚未开始编码；技术栈与平台切分原则见大仓库 PLAN.md。
