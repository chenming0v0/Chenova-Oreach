# 更新记录 / Changelog

遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased]

## [0.5.1-m2] - 2026-11-29

### Fixed
- 配对码流程修正：客户端生成并展示 4 位 PIN，宿主在待批准列表中输入该 PIN 批准；修复宿主批准调用错误 FFI 方法/参数的问题。
- UI 点击级 E2E（10 项）覆盖导航、服务器添加、账号登录成功/失败、线路选择、宿主开关、客户端 PIN、宿主批准。

### Added
- cf-edge 公益后端一键部署流水线（GitHub Actions，需 CF secrets）。

## [0.5.0-m2] - 2026-11-29

### Added
- **音频链路**：新增 `mofo-audio`（opusic-sys 多流解码 + cpal 播放），Moonlight 音频回调接入，串流默认带音频；无输出设备时仅解码统计不崩溃。
- 音频诊断：common-c 音频 init/首个包日志；stream-probe `--audio` 与音频包统计；云端冒烟启用音频（runner 无音源，init 协商通过）。
- 账号登录真实联调：`mofo-account` / `account-probe` 进入 onexus-smoke，覆盖注册/登录/设备绑定。

## [0.4.0-m2] - 2026-11-29

### Changed
- **宿主核心改为 Sunshine 源码二改构建**：固定上游 tag + 本仓库补丁（headless 默认、Web 前端不构建、Publisher=MoFo），CI 编译 `mofo-host-core.exe`；MSI 不再包含官方 `sunshine.exe`、托盘或第三方网页。
- 用户可见文案去掉 Sunshine/Moonlight 品牌，统一为「宿主核心」「高清串流」。

### Added
- 真实账号闭环：官方/自建后端登录与注册、账号会话持久化、后端切换、Tailscale auth key 登录、设备名同步、线路延迟实测。
- UI 去演示化：设备来自引擎、服务器配置落盘、线路真实生成、未登录显示未登录。
- 后端云端冒烟：Onexus server（HTTPS 自签）与 cf-edge（本地 Workers/D1/KV）+ 客户端信令 TLS 钉扎全链路通过。

## [0.3.1-m2] - 2026-11-29

### Fixed
- Sunshine 凭据与状态文件路径统一：`--creds` 写入与启动读取使用同一 `sunshine_state.json`，修复 Web UI 一直停在欢迎页、`/api/pin` 不可用的问题。
- 云端冒烟（GitHub Actions Windows runner）通过：Sunshine 启动 → 配对批准 → Desktop 应用 launch → Moonlight 首帧 1280×720 解码成功（24.3s，画面为 runner 黑色桌面 + 鼠标指针）。

## [0.3.0-m2] - 2026-11-29

### Added
- **M2 Windows↔Windows 串流管线（代码与打包完成）**：
  - 宿主：`mofo-sunshine-host` 管理内置 Sunshine 便携版（官方 v2026.914.233613，lessmsi 解包随 MSI 分发），`--creds` 配置、`/api/pin` 配对码读取与批准。
  - 客户端：`mofo-pairing`（5 阶段配对 + serverinfo/applist/launch，TLS 钉扎与客户端证书）、`mofo-moonlight`（vendored moonlight-common-c + mbedTLS 静态构建，GPLv3）、`mofo-video`（OpenH264 解码 → RGBA）。
  - FFI：`pair / listApps / startStream / stopStream / sendMouse* / sendKey / sendScroll / FrameSink`，以及 `startSunshine / stopSunshine / sunshineStatus / pendingPairings / approvePairing`。
  - 桌面 UI：`StreamingScreen`（Canvas 渲染、键鼠回传）、连接页 Moonlight 串流卡片、被控端 Sunshine 开关与配对码批准；UniFFI Kotlin 绑定随桌面构建。
  - CI：`exe-desktop` 先构建引擎 dll 并生成绑定，MSI 内置 Sunshine + `mofo_engine.dll`（约 107.6MB）。
- 高保真原型与 UU 式四 Tab/线路选择（Android + Windows 16 张预览）。
- 说明：音频未接；真机串流验证按要求不在本机进行，留待云端/用户环境。

## [0.2.0-m1] - 2026-11-29

### Added
- Tailscale 真接入（官方 `tailscale` 0.7.1：Device/auth key/udp_bind/PacketIo）。
- 真实 UDP 会话层（握手、ChaCha20-Poly1305 数据、心跳、丢包恢复）与 FFI 全链路（含自签证书指纹钉扎）。
- UU 式四 Tab 布局、账号优先级（官方 > 自建 > Tailscale）、线路选择磨砂面板。

### Added
- M1 KMP 工程骨架：Gradle 根置于 `app/`，三模块结构（`shared` KMP 共享层 + `androidApp` Android 壳 + `desktopApp` Windows 壳），Kotlin 2.4.21 + AGP 9.5.3 + Compose Multiplatform 1.12.2 + miuix 0.9.4。
- 共享 UI 骨架（commonMain）：设备首页（被控端开关 + 设备列表）、连接页（会话状态机展示）、服务器页（公益/自建配置档 + 添加抽屉 + TOFU 指纹弹窗）、设置页（设备名/身份指纹/.ornkey 导入入口）。
- 会话状态模型与 `EngineBridge` 接口（`NoopEngineBridge` 空实现，M2 接 UniFFI 真绑定）。
- Android 壳：`MainActivity` + 清单权限（INTERNET / 前台服务 / 通知）+ 无 ActionBar 主题。
- Windows 壳：标准 Compose Window + 引擎 dll 候选路径探测与缺失降级提示条 + 托盘骨架。
- CI：`build-app.yml`（ubuntu-latest 出 APK）、`exe-desktop.yml`（windows-latest 出 MSI），tag 触发自动附加到 GitHub Release，附 `SHA256SUMS`。
- Rust 引擎骨架：`engine/` Cargo workspace（`ffi` / `uniffi-bindgen` / `tunnel` / `mini-backend` / `client` / `host`），UniFFI 0.32.2 proc-macro 导出 `MofoEngine`（init/start_discovery/start_host/connect/disconnect/get_devices/status）。
- 内嵌 mini 后端：UDP 47832 广播发现（2 秒 beacon、`0x08 BEACON` / `0x09 BEACON_ACK`），设备表经 FFI `get_devices` 暴露。
- 隧道抽象：`Tunnel` trait + 直连 `NullTunnel`；官方 `tailscale` 0.7.1 以 feature 门控（Windows），Android 走 Ornova 直连。
- `engine/STITCHING.md`：Sunshine / moonlight-embedded 的 GPLv3 搬迁边界与 SPDX 标注规则。
- CI：`engine.yml`（windows-latest：fmt/clippy/test + dll + Kotlin 绑定 + `SHA256SUMS`，tag 附 Release）。
- 仓库立项与目录骨架：`app/src/{common,android,desktop}`、`engine/{ffi,client,host}`、`virtual-display`。
- AGPL-3.0 许可证。
- 隧道模块 `engine/tunnel`：Tailscale 以 tsnet 方式进程内嵌入，不占用系统 VPN 槽位。
- 安全定案：强制 HTTPS + 自签名证书指纹钉扎；登录页「高级」支持添加自有服务器（URL + 凭据），多配置档，凭据存 Keystore/DPAPI。
- 首次连接（TOFU）与指纹轮换：自签名服务器首次连接弹指纹确认（对照 TUI 输出核对）；指纹变更时要求重新确认，防静默替换。

### Notes
- 尚未开始编码；技术栈与平台切分原则见大仓库 PLAN.md。
