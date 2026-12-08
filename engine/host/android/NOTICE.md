# 来源与许可

Sunshine来源：https://github.com/SunshineStream/Sunshine ，固定提交 `738edb646494753fed1a4e4155389ae8e6e11fba`，GPL-3.0-only。完整许可文本保存在本目录 `LICENSE.sunshine`；原上游文件的版权、注释与许可在stage时完整保留。

`third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch` 是该版本的Android适配差异，继承GPL-3.0-only。`native/audio_android.cpp` 的Opus配置表和编码参数取自该版本 `src/audio.cpp`，文件标注GPL-3.0-only与来源。

其他独立Android/Rust/Java/Kotlin/构建/检查模块采用仓库AGPL-3.0-only，源文件标有SPDX；主工程AGPL许可文本随发行物保留。组合分发须按现有合规流程提供相应源码、构建配置、补丁、依赖清单和许可文本。

Sunshine自己的moonlight-common-c使用 `b4ee1cea3d19e13c0b37c26585e6b1ee174effcb`（GPL-3.0-only）。ENet、nanors、Simple-Web-Server、nlohmann-json为MIT；OpenSSL为Apache-2.0；Opus为BSD-3-Clause；curl为curl许可。各依赖原始许可证由`third_party/media/upstreams.lock.json`对应源码包与发行流程保留，本目录不覆盖公共锁或第三方清单。

本目录未复制Windows/Linux桌面采集实现、未引入另一套流媒体协议。测试中的AVC短字节序列仅检查封装转换，不作为MediaProjection或真实媒体成功证据。


Shizuku API/provider 13.1.5 来源 https://github.com/RikkaApps/Shizuku-API ，MIT，Copyright (c) 2021 RikkaW。完整许可保存在 `LICENSE.shizuku-api`。应用发行时保留该许可与依赖说明，不捆绑 Shizuku 管理器 APK。

新增 `androidApp/.../media/host/input/` 为本项目独立实现，使用官方 UserService 生命周期、Android 输入 API 和现有 GameStream 事件合同；未复制 connect-screen 或其他 Sunshine Android 应用源码。研究出处见超仓 `ANDROID_SHIZUKU_INTEGRATION_PLAN.md`。

libsu service/core 6.0.0 来源 https://github.com/topjohnwu/libsu ，Apache-2.0，Copyright John "topjohnwu" Wu；完整许可见 `LICENSE.libsu`。Dhizuku-API 2.8.0 来源 https://github.com/iamr0s/Dhizuku-API ，MIT；完整许可见 `LICENSE.dhizuku-api`。三项依赖许可同时放入 APK 的 `assets/licenses/`。

无障碍自动恢复借鉴启用列表监听与服务重绑的公开机制，独立实现于 `androidApp/.../privileges/AccessibilityKeeperService.kt`，只维护本应用组件。参考项目 https://github.com/WuDi-ZhanShen/AccessibilityManager 与 https://github.com/luqijun9/AccessibilityManager 未提供明确根许可证，本次未复制其代码或打包其应用。
