# 更新记录 / Changelog

遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### Added
- M1 KMP 工程骨架：Gradle 根置于 `app/`，三模块结构（`shared` KMP 共享层 + `androidApp` Android 壳 + `desktopApp` Windows 壳），Kotlin 2.4.21 + AGP 9.5.3 + Compose Multiplatform 1.12.2 + miuix 0.9.4。
- 共享 UI 骨架（commonMain）：设备首页（被控端开关 + 设备列表）、连接页（会话状态机展示）、服务器页（公益/自建配置档 + 添加抽屉 + TOFU 指纹弹窗）、设置页（设备名/身份指纹/.ornkey 导入入口）。
- 会话状态模型与 `EngineBridge` 接口（`NoopEngineBridge` 空实现，M2 接 UniFFI 真绑定）。
- Android 壳：`MainActivity` + 清单权限（INTERNET / 前台服务 / 通知）+ 无 ActionBar 主题。
- Windows 壳：标准 Compose Window + 引擎 dll 候选路径探测与缺失降级提示条 + 托盘骨架。
- CI：`build-app.yml`（ubuntu-latest 出 APK）、`exe-desktop.yml`（windows-latest 出 MSI），tag 触发自动附加到 GitHub Release，附 `SHA256SUMS`。
- 仓库立项与目录骨架：`app/src/{common,android,desktop}`、`engine/{ffi,client,host}`、`virtual-display`。
- AGPL-3.0 许可证。
- 隧道模块 `engine/tunnel`：Tailscale 以 tsnet 方式进程内嵌入，不占用系统 VPN 槽位。
- 安全定案：强制 HTTPS + 自签名证书指纹钉扎；登录页「高级」支持添加自有服务器（URL + 凭据），多配置档，凭据存 Keystore/DPAPI。
- 首次连接（TOFU）与指纹轮换：自签名服务器首次连接弹指纹确认（对照 TUI 输出核对）；指纹变更时要求重新确认，防静默替换。

### Notes
- 尚未开始编码；技术栈与平台切分原则见大仓库 PLAN.md。
