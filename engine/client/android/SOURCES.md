# Android 媒体 sink 来源与构建依赖

## 固定参考

Moonlight Android：`moonlight-stream/moonlight-android`，revision
`b48494cb96bff23d8886c4775cc4f39a1075495d`。来源归档 SHA-256：
`92820032a6e59306018a30e5600cf6bde5d4ab8b528f396f4a741876a6d34e3d`。
上游版权及贡献者归属保留为 Moonlight Android 原作者/贡献者；本目录的 GPL 文件采用 GPL-3.0-only，附原 `LICENSE.txt` 为 `LICENSE.GPL-3.0`。

| 本目录文件 | 上游参考及本次裁取 |
|---|---|
| `java/.../CodecSelector.java` | `app/src/main/java/com/limelight/binding/video/MediaCodecHelper.java`，硬件/软件判断、低延迟能力优先、Qualcomm/Exynos/HiSilicon/MediaTek/Amlogic 配置及标准配置回退。删去 Activity、偏好及旧设备全表。 |
| `java/.../CodecDecoder.java` | `binding/video/MediaCodecDecoderRenderer.java:640–674,1346–1555`，MediaCodec/Surface、完整参数集提交、真实呈现计时；改为完整 AU 的同步借用复制和独立输出线程，增加 PTS 票据、显式 join、取消/重配置。 |
| `java/.../AvcAccessUnit.java` | 同文件 SPS/VUI 处理策略；新写有限 SPS 位解析器，无 JCodec 依赖。保持真实 num_ref_frames 与已有 bitstream restriction；只给缺失 restriction 的低延迟 GameStream AVC 补缓冲上界。未引入旧 Intel baseline profile hack。 |
| `java/.../AudioOutput.java` | `binding/audio/AndroidAudioRenderer.java`，实际最小缓冲、低延迟尝试、AudioTrack pause/flush/release；改成非阻塞写及 40ms 有界 PCM 队列，按播放头统计。 |
| `native/audio_opus.cpp` | `app/src/main/jni/moonlight-core/callbacks.c:203–278`，Opus multistream 参数和映射；改成每 owner decoder、native PCM DirectByteBuffer 同步复制与显式清理。 |

其他新独立接口、JNI/registry 包装、Rust/Kotlin 和测试文件标 AGPL-3.0-only。
不编译 Moonlight Android 的 `moonlight-core`、旧 common-c gitlink 或上游 Activity。
协议唯一实例由 `engine/media-client` 的 b618ef common-c 提供。

## 实际依赖

- Android framework API24+：MediaCodec、Surface、AudioTrack、PixelCopy（仅测试）；API26/29/30 字段按版本访问。
- Opus 1.6.1，revision `22244de5a79bd1d6d623c32e72bf1954b56235be`，BSD-3-Clause。来源由 `third_party/media/upstreams.lock.json` 校验，静态链接进本库；分发须带 Opus COPYING 和相应完整源码。
- NDK `28.2.13676358`，`libc++_shared.so` 与所有其他 Android native 产物统一此版本；CMake≥3.24、C++17。arm64-v8a/x86_64、API24、16KB ELF 对齐。
- Rust 1.100.1：`oreach-media-api`、`oreach-media-client`、libloading 0.8.9、serde_json 1.0.154。
- Kotlin 壳使用应用已有 coroutines-android；Java 使用 Android 自带 org.json，无新增 Maven 解码器。
- 云端测试生成器用 FFmpeg 的 libx264/libopus；仅测试产物依赖 FFmpeg，不打入 APK。

最终构建 owner 将本目录修改源码、原上游归档、Opus、LICENSE/NOTICE 收入同版本源码资产和 SBOM。

## 平台 API 核对入口

- [MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)
- [MediaCodec.OnFrameRenderedListener](https://developer.android.com/reference/android/media/MediaCodec.OnFrameRenderedListener)
- [AudioFormat](https://developer.android.com/reference/android/media/AudioFormat)
- [AudioTrack](https://developer.android.com/reference/android/media/AudioTrack)
- [PixelCopy](https://developer.android.com/reference/android/view/PixelCopy)
