# Chenova-Oreach · 辰夕易达

> 单应用双角色的远程控制主应用：**Windows exe + Android app 二合一**。
> 同一个程序，既是控制端，也是被控端。

本仓库是 [MoFo-Remote](https://github.com/chenming0v0/MoFo-Remote) 大仓库的子项目。

## 技术栈

- UI：Kotlin Multiplatform + **Compose Multiplatform**，组件库 [miuix](https://github.com/miuix-kotlin-multiplatform/miuix)；
- 引擎：Rust（UniFFI 暴露给 Kotlin），缝合 **Moonlight**（控制端：解码、渲染、输入回传）与 **Sunshine**（被控端：采集、编码、主机服务）二次修改；
- 隧道：内嵌 **Tailscale**（tsnet 技术，进程内用户态 WireGuard）——无需安装 Tailscale 客户端、不占用系统 VPN 槽位，登录后数秒直连（`engine/tunnel`）；
- 网络：依赖 [Chenova-Ornova](https://github.com/chenming0v0/Chenova-Ornova)（辰转星协议）；
- 安全：**强制 HTTPS**（明文一律拒绝）；自签名证书走指纹钉扎（TOFU）；登录页默认公益服务器，「高级」可添加自有服务器（URL + 该服务器凭据），多配置档切换，凭据存 Keystore / DPAPI。

## 目录

```
app/
├── build.gradle.kts        # Gradle 根（三模块：shared / androidApp / desktopApp）
├── gradle/libs.versions.toml
├── shared/                 # KMP 共享层：miuix UI、会话状态机、设备管理、EngineBridge
├── androidApp/             # Android 壳：MainActivity、权限、资源
└── desktopApp/             # Windows 壳：JVM 入口、加载引擎 dll、托盘、MSI 打包
engine/
├── ffi/               # 对 KMP 暴露的统一接口（唯一跨界层）
├── tunnel/            # Tailscale 隧道（tsnet 进程内嵌入，双角色共用）
├── session/           # 辰转星会话层：真实 UDP 握手、加密数据、信令客户端
├── mini-backend/      # 局域网发现（UDP 47832 beacon）
├── client/            # 控制端管线（Moonlight 二改）windows/ + android/
└── host/              # 被控端管线（Sunshine 二改）windows/ + android/
virtual-display/       # 手机作副屏：虚拟显示器驱动（Windows 侧）
```

## 构建

Gradle 根在 `app/` 目录，构建统一由 GitHub Actions 执行：

- Android APK：`.github/workflows/build-app.yml`（`./gradlew :androidApp:assembleRelease`），产物 `Chenova-Oreach-app-<版本>.apk`；
- Windows 安装包：`.github/workflows/exe-desktop.yml`（`./gradlew :desktopApp:packageReleaseDistributionForCurrentOS`），产物 `Chenova-Oreach-exe-<版本>.msi`；
- 打 `v*` tag 时两条流水线自动把产物（含 `SHA256SUMS`）附到 GitHub Release。

本地仅做配置检查（`./gradlew tasks`），不产构建产物。

Rust 引擎（`engine/`）是独立 Cargo workspace，CI 见 `.github/workflows/engine.yml`：
windows-latest 上执行 `cargo fmt/clippy/test`，构建 `mofo_engine.dll` 并用 UniFFI 生成
Kotlin 绑定，产物 `mofo-engine-windows`（dll + 绑定 + `SHA256SUMS`）随 tag 附到 Release。
引擎依赖 `Chenova-Ornova` 的 `dev` 分支（Cargo git 依赖，按包名自动定位 `impl/` 子目录 crate）。
发布 dll 以 `--features tailscale` 构建，包含进程内 Tailnet 能力；默认构建（Android 路径）不启用。

会话层已接通真实 UDP：`mofo-session` 在系统 socket 或 tailnet netstack 上驱动
`HELLO → HELLO_ACK → KX → KX_CONFIRM` 握手与 ChaCha20-Poly1305 加密数据，
集成测试覆盖握手、加密回显与篡改报文拒绝（`cargo test -p mofo-session`）。
FFI 暴露 `startHost / connect / send / recv / disconnect / startTailscale /
startHostTailnet / connectTailnet`，身份密钥支持 `.ornkey` 导入。

## 平台

仅 Windows 与 Android。iOS / macOS 不在计划内。

## 状态

M1.5 已落地：KMP 工程与 miuix 五页面 UI、真实 Rust 会话层（UDP 握手 + 加密数据 + 信令寻址）、
进程内 Tailscale 接入、FFI 全链路（身份/被控监听/连接/收发/断开）、局域网 beacon 发现、
APK/MSI/dll 三条 CI 产物线。流媒体管线（Sunshine 采集 / Moonlight 解码渲染）在 M2 接入。
路线图见大仓库 [PLAN](https://github.com/chenming0v0/MoFo-Remote/blob/main/PLAN.md)。

## 许可

AGPL-3.0。对上游 GPL 代码（Moonlight / Sunshine）的修改依据 GPLv3 第 13 条以 AGPLv3 对外授权，保留全部上游版权声明。

不接受外部 PR；不接受捐赠与赞助；本项目不会被收购。
