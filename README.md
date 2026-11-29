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

## 平台

仅 Windows 与 Android。iOS / macOS 不在计划内。

## 状态

M1 骨架已落地：KMP 工程（commonMain / androidMain / desktopMain）、miuix 五页面 UI 骨架、会话状态机与 `EngineBridge` 接口、Windows 壳（引擎探测降级 + 托盘）、CI 构建流水线。真实引擎与流媒体管线在 M2 接入。路线图见大仓库 [PLAN](https://github.com/chenming0v0/MoFo-Remote/blob/main/PLAN.md)。

## 许可

AGPL-3.0。对上游 GPL 代码（Moonlight / Sunshine）的修改依据 GPLv3 第 13 条以 AGPLv3 对外授权，保留全部上游版权声明。

不接受外部 PR；不接受捐赠与赞助；本项目不会被收购。
