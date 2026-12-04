# 来源与许可

Sunshine来源：https://github.com/SunshineStream/Sunshine ，固定提交 `738edb646494753fed1a4e4155389ae8e6e11fba`，GPL-3.0-only。完整许可文本保存在本目录 `LICENSE.sunshine`；原上游文件的版权、注释与许可在stage时完整保留。

`third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch` 是该版本的Android适配差异，继承GPL-3.0-only。`native/audio_android.cpp` 的Opus配置表和编码参数取自该版本 `src/audio.cpp`，文件标注GPL-3.0-only与来源。

其他独立Android/Rust/Java/Kotlin/构建/检查模块采用仓库AGPL-3.0-only，源文件标有SPDX；主工程AGPL许可文本随发行物保留。组合分发须按现有合规流程提供相应源码、构建配置、补丁、依赖清单和许可文本。

Sunshine自己的moonlight-common-c使用 `b4ee1cea3d19e13c0b37c26585e6b1ee174effcb`（GPL-3.0-only）。ENet、nanors、Simple-Web-Server、nlohmann-json为MIT；OpenSSL为Apache-2.0；Opus为BSD-3-Clause；curl为curl许可。各依赖原始许可证由`third_party/media/upstreams.lock.json`对应源码包与发行流程保留，本目录不覆盖公共锁或第三方清单。

本目录未复制Windows/Linux桌面采集实现、未引入另一套流媒体协议。测试中的AVC短字节序列仅检查封装转换，不作为MediaProjection或真实媒体成功证据。
