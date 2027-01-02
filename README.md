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
└── src/
    ├── common/        # 共享：miuix UI、会话状态机、设备管理、协议调用
    ├── android/       # Android 壳：权限、前台服务、系统输入桥
    └── desktop/       # Windows 壳：JVM 入口、加载引擎 dll
engine/
├── ffi/               # 对 KMP 暴露的统一接口（唯一跨界层）
├── tunnel/            # Tailscale 隧道（tsnet 进程内嵌入，双角色共用）
├── client/            # 控制端管线（Moonlight 二改）windows/ + android/
└── host/              # 被控端管线（Sunshine 二改）windows/ + android/
virtual-display/       # 手机作副屏：虚拟显示器驱动（Windows 侧）
```

## 平台

仅 Windows 与 Android。iOS / macOS 不在计划内。

## 视频编码

流建立前按主机与控制端各自已探测的 codec、分辨率和帧率交集自动选择 AV1、HEVC、H.264；没有高级格式共同能力时保留 H.264 回退。HEVC Main 与 AV1 Main8 仅限 SDR 8-bit，并且必须由实际硬件能力探测确认；未探测的格式或模式不应发布为可用。探测成功不等于持续吞吐保证，实际帧率仍需在目标设备验收。各平台支持范围以对应 host/client 能力报告为准。

## 云端测试与打包

- [01 · 自动化测试](.github/workflows/ci.yml) 在 `dev` 推送时按变更路径选择共享界面、Linux 引擎、QUIC、隧道、桌面输入和虚拟显示器测试。手动运行可验证共享界面与三平台引擎。合入 `main` 只核对来源分支。
- [02 · 构建客户端与安装器](.github/workflows/build.yml) 可按平台取包。推送 `v*` 标签时同时构建 ARM64 签名 APK、Windows x64 便携包和安装器。

[构建选项与下载命令](scripts/release_media/README.md) · [安装项目](https://github.com/chenming0v0/Chenova-Installer) · [本机 Docker 截图](https://github.com/chenming0v0/MoFo-Remote/tree/dev/scripts/android_screenshots)

## 许可

自有代码使用 AGPL-3.0；Moonlight / Sunshine 的 GPLv3 代码及其修改继续保留 GPLv3。依两种许可第 13 条组合分发时，组合程序遵守 AGPLv3 的网络源码提供要求，保留全部上游版权声明及对应源码。

不接受外部 PR；不接受捐赠与赞助；本项目不会被收购。
