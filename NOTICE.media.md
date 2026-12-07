# 媒体组件来源与许可

Chenova Oreach 自有构建脚本和独立实现采用 AGPL-3.0-only。Sunshine、Moonlight 及其他上游源文件保留原始版权和许可；修改不会将 GPL 上游重新许可为 AGPL。每个发布版本应同时提供同次 CI 的完整对应源码包与 `BUILD-INFO.json`。

Sunshine 固定为 `SunshineStream/Sunshine@738edb646494753fed1a4e4155389ae8e6e11fba`；客户端 common-c 固定为 `moonlight-stream/moonlight-common-c@b618ef257573b49d779ed8bf47ff1f46deca7154`。Sunshine 自带 common-c 保留其独立固定版本。来源 URL、全部消费 gitlinks、归档或逐文件 hash、补丁 hash 与构建选项见 `third_party/media/upstreams.lock.json`，实际源码账本随资产交付。

主要许可：Sunshine/common-c 为 GPL-3.0-only；消费的 Embedded libgamestream 为 GPL-3.0-or-later；ENet/nanors、nlohmann-json、LizardByte 公共库、ViGEmClient 等为 MIT；OpenSSL 3 为 Apache-2.0；Opus 为 BSD-3-Clause；SDL2 为 Zlib；curl 为 curl；Expat 为 MIT。FFmpeg 使用 build-deps 的 GPL 编码配置，x264/x265 原许可保留；不可将整包标为 LGPL。逐文件例外与第三方正文随源码和许可证目录保留。

Android Moonlight 的 `org.jcodec:jcodec:0.2.5` 对应 JCodec 官方 commit `05b2e96dc7970fff12b7226ed057d77c39b6b7ae`，完整来源归档收录于源码包 `upstream/jcodec/`。官方没有 0.2.5 tag；该 commit 由 Maven 发布 JAR 的构建记录定位，全部 708 份 Java 源文件与 Maven sources.jar 逐字节一致。原始 POM 的版本号为 `0.2.4-SNAPSHOT`，发布 POM 为 `0.2.5`，其余字节一致；发布物 URL 和摘要保存在来源锁的 `maven` 记录中。

JCodec 主体采用 BSD-2-Clause，`Preconditions.java` 保留 Guava Authors 的 Apache-2.0 声明，测试用 `HexDump.java` 保留 Apache Software Foundation 声明，`StringUtils.java` 保留 Apache Commons 来源说明；JAAD 文件保留 Public Domain 与 JCodec 修改部分的 FreeBSD 声明。包级许可记录为 `BSD-2-Clause AND Apache-2.0`。上述 BSD 正文及 Apache 文件声明位于 `licenses/media/upstream/jcodec/`，Apache-2.0 完整正文位于 `licenses/media/upstream/vulkan-headers-c46850864f/LICENSES/Apache-2.0.txt`，并随源码资产的 `licenses/vulkan-headers-c46850864f/LICENSES/Apache-2.0.txt` 交付；来源锁的 `license_text_refs` 绑定该正文的组件、路径和摘要。

Windows 播放端补帧使用 Davinder Singh 在 FFmpeg 中实现的三步运动搜索及其 Direct3D 11 移植，许可为 LGPL-2.1-or-later。对应源码中的 `engine/client/windows/native/gap/ffmpeg-motion/` 包含版权声明和许可正文。

libvirtualhid 固定仓库混合 MIT 与 LizardByte SAL。该分发仅消费 MIT 库及 SendInput 路径，排除 Windows/macOS broker、驱动、受限共享头和标记 SAL 的测试源；固定补丁禁止自动连接驱动 broker，并使用明确返回不可用的上游许可管理实现。不会分发 SAL 驱动、broker 或 MSI。HIDMaestro 描述符的 MIT 署名单独保留。排除清单与变更补丁均写入来源锁。

Windows Sunshine 的运行库、Web UI npm 组件及 build-deps FFmpeg 产物具有独立来源和许可。云端生成 expanded lock、许可证实体与 SPDX SBOM；首次环境快照标为待审核，不把解析出的版本当作已完成的许可证审查结论。

许可正文位于 `licenses/media/upstream/`（固定来源）及运行/源码资产的 `licenses/`、`windows-dependencies/`（云端实际依赖）。`licenses/media/catalog.json` 记录固定正文 hash。所有源码包保留隐藏文件、必要补丁和构建说明；URL 列表不替代源码实体。

任务60将受控Windows host补丁及Moonlight公共客户端补丁的hash、工具与完整修改源码纳入来源账本。Windows客户端的OpenSSL/curl/Expat、SDL2/Opus、FFmpeg/x264由同一来源锁构建；MSYS2实际工具链和运行依赖另带签名验证后的二进制、源码、许可与待审核/锁定状态。FFmpeg客户端测试工具启用GPL x264，不以LGPL声明整包。
