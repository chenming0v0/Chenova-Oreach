# Android MediaCodec/Surface/AudioTrack 云端交接

本目录提供实际生产 sink 的 JNI instrumentation、云端原生构建与样本生成入口。本机只做源码阅读与静态检查，不得执行构建、FFmpeg、adb或媒体测试。

## 装配前置

1. 构建 owner 在 `engine/Cargo.toml` workspace 登记 `media-api`、`media-client`、`client/android`；消费方添加 `oreach-android-media = { path = "../client/android" }`（根据实际 crate 调整相对路径）。
2. 应用初始化阶段、调用 Rust factory 之前执行 `NativeBridge.initialize()`。它通过应用 ClassLoader 加载 `liboreach_android_media.so`，JNI_OnLoad 缓存 Java 类和方法、RegisterNatives；无需修改 oreach_engine 的 JNI_OnLoad。
3. 最终 ffi owner 的统一 registry 实现固定 `register_surface/acquire_surface/unregister_surface/release_platform_pin`。JNI 注册 Surface 的入口仍属于 ffi，不能另建第二个 registry。
4. `androidApp/build.gradle.kts`已经接入解码模块java/compat/vendor源集、真实JCodec 0.2.5依赖、
   R8规则和debug/release初始化Provider清单。debug清单还保留现有两个云端测试Activity；
   将来修改`androidApp/src/debug/AndroidManifest.xml`时，同步更新解码模块debug清单，静态检查会检测遗漏。
   应用主Manifest、MainActivity及既有Surface registry接口不需要额外修改。

Provider在主线程初始化真实application Context和Activity适配；renderer选用上游低延迟模式，
SurfaceHolder只借用现有Surface，不拥有窗口或Surface生命周期。音频与输入能力沿用原有实现。
源文件来源与事件统计精确定义见`engine/client/android/SOURCES.md`。

## Rust 消费示例

```rust
use oreach_android_media::{AndroidMediaLibrary, AndroidSinkFactory, AndroidSinkOptions, SurfaceRegistry};
use oreach_media_api::native;
use std::{path::Path, sync::Arc};

// 必须在 NativeBridge.initialize() 后；路径来自 ApplicationInfo.nativeLibraryDir。
let library = unsafe { AndroidMediaLibrary::load(Path::new(native_library_dir).join("liboreach_android_media.so").as_path())? };
// 指针来自同一 oreach_engine 模块；不是 SurfaceId 转换成的地址。
let registry = unsafe { SurfaceRegistry::new(
    platform_token,
    native::oreach_media_acquire_surface_v1,
    native::oreach_media_release_platform_pin_v1,
)? };
let factory = Arc::new(AndroidSinkFactory {
    library, registry,
    options: AndroidSinkOptions { forced_codec: String::new() },
});
// factory 注入任务51 MoonlightClient 的 NativeSinkFactory 参数。
// Emulator 诊断可明确指定 forced_codec="c2.android.avc.decoder"。
```

`NativeSinkFactory::create(surface, context, options, events)` 消费现有51接口，自动根据 `options.audio == Muted` 设置静音；video/audio 表只交51。回调 context/版本/大小按45固定合同校验。解码能力按本机实际 decoder 与精确尺寸/帧率探测；H.264 保留兼容模式，HEVC Main/AV1 Main8 仅报告可用硬件模式并要求实际选中的 codec 与 `ClientStart` 一致。全部限定 SDR 8-bit；无法解码所选格式时返回错误，不得在已开始的会话内静默换码。跨端自动选择由 host/client 能力交集决定，优先 AV1→HEVC→H.264，旧端或无高级格式交集使用 H.264。

`close()` 先要求 client_stop 和两张表的 cleanup 完成，再 destroy owner，最后 release pin。busy/cleanup 失败须重试，不发布 Closed。JNI DirectByteBuffer 不跨调用保存；视频进入 MediaCodec 前由 Java 自有缓冲复制，音频 native Opus 解码后同步复制为有界 PCM 队列。registry 自己回收 Surface GlobalRef/ANativeWindow；sink 只释放自身 bridge GlobalRef。

## Kotlin 消费示例

```kotlin
val mapper = ClientInputMapper { requestJson ->
    // 交给应用的有界 media.input 队列。整批接受后返回；失败抛异常，不能丢按键抬起。
    mediaInputQueue.enqueue(requestJson)
}
// 下列 coordinator 是 Application/SessionController 的适配对象，跨 Activity 存活。
val surfaces = ClientSurfaceLifecycle(coordinator, applicationScope)
val view = AndroidMediaView(context, surfaces, mapper)
view.videoGeometry(1280, 720)
mapper.capabilities = negotiatedInputCapabilities
mapper.session(mediaId, generation, active = true)
// Compose: AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
```

`ClientSurfaceSession` 是最终壳装配所需的精确接口：

- `registerSurface(Surface): Long`：调用 ffi 唯一 registry 注册，返回 SurfaceId。
- `unregisterSurface(id): Boolean`：成功 true；busy false；其他失败抛异常。第一次调用立即失效 ID，不能等停止完成才失效。
- `interruptForSurfaceLoss(id)`：立即取消关联的 start/连接；不得排在阻塞 start 后。
- `stopAndAwaitClosed(id)`：等待旧连接和全部 pins 回收，可重复调用，失败保留回收状态。
- `connectSurface(id)`：用应用级当前授权会话、offer、options 发新 `media.client.start`，生成新 media_id，不能恢复旧 SurfaceId。
- `surfaceFailure(error)`：进入应用错误呈现/重试路径。

`destroyed()` 先调用 NativeBridge 同步 detach 屏障，再立即 cancel/unregister，异步等待 stop/join 和最终 unregister。新 Surface 连接排在旧资源回收后。取消后的 Activity 不持有 Engine 生命周期；清理失败可调用 `retryCleanup()`。

`mapper` 只在连接且有焦点时发输入；失焦/切换模式发送 release_all。DIRECT 模式仅在 host touch capability 为真时发多点 touch，否则转换为单指绝对鼠标；TRACKPAD 提供相对移动、短点按、按住拖动。键码和 IME 文本分流；坐标剔除 letterbox，远端 width/height 使用实际流几何。能力要取双方协商交集，不能用本机支持 touch 推断 host 支持 touch。

## 真正云端执行

先由构建 owner 使用锁文件获取并校验依赖。现有 `scripts/media/build.py` 仍只有 Windows Sunshine 分支，不是本实现的 Android 构建入口。

GitHub hosted Ubuntu、JDK21、Rust1.100.1、仓库 Gradle 版本，安装 Android SDK/NDK28.2.13676358、CMake/Ninja、FFmpeg。以下在仓库 `Chenova-Oreach` 根执行：

```bash
python3 tests/media/android-client/cloud_build.py \
  --abi x86_64 --ndk "$ANDROID_SDK_ROOT/ndk/28.2.13676358" \
  --opus-source "$VERIFIED_MEDIA_SOURCES/opus" --tests
python3 tests/media/android-client/cloud_build.py \
  --abi arm64-v8a --ndk "$ANDROID_SDK_ROOT/ndk/28.2.13676358" \
  --opus-source "$VERIFIED_MEDIA_SOURCES/opus"
cargo check --manifest-path engine/Cargo.toml -p oreach-android-media --target x86_64-linux-android
cargo check --manifest-path engine/Cargo.toml -p oreach-android-media --target aarch64-linux-android
# 应用现有云端流程先生成 liboreach_engine.so 和 UniFFI Kotlin，再打 APK：
./gradlew :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest -PandroidAbis=x86_64
```

两个 ABI 在独立云端 job 输出，避免 generated 目录交叉污染。`cloud_build.py` 真实编译生产 so 和可选测试 so，把库放入上述 generated 路径；Opus 静态链接，libc++ 使用同 NDK 原件。它打印 readelf 程序头和动态依赖；最终构建 owner 对**所有打包 so**检查 16KB LOAD 对齐，并用 build-tools 37 `zipalign -c -P 16 -v 4 <apk>` 检查 APK，不使用 pickFirst 掩盖重复库。

KVM AVD API24/34/37 分别启动后（arm64 单独在真正云端真机/设备 runner）：

```bash
export ANDROID_SERIAL=emulator-5554
export MEDIA_APP_APK=androidApp/build/outputs/apk/debug/androidApp-debug.apk
export MEDIA_TEST_APK=androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
export MEDIA_CODEC=c2.android.avc.decoder   # API24 可用 OMX.google.h264.decoder；真机可留空。
bash tests/media/android-client/cloud_instrumentation.sh
```

测试类：

- `io.github.chenming0v0.oreach.android.media.client.AndroidMediaSinkTest`：通过生产 C ABI 解真实 H.264/Opus；检查至少60次真实呈现、两个不相同 PixelCopy 图像、播放头≥48000帧、坏 AU 请求 IDR 后恢复；活跃期间 Activity recreate→真实 Surface 销毁→无继续呈现→cleanup；第二连接、错误 codec 清理后重连。
- `io.github.chenming0v0.oreach.android.media.client.ClientInputMapperTest`：真实 Android MotionEvent/KeyEvent 的 blackbar 坐标、单指鼠标回退、失焦释放、IME 分流。此测试不证明远端 OS 收到输入。

云端证据：`build/media-evidence/android-client/instrumentation.txt`、`logcat.txt`、拉取的 `media-evidence/sink-{0,1}.json` 和 `pass-{0,1}-{before,after}.png`。测试 APK 私有的 fixture bridge 自己持有测试 Surface 引用；生产仍只接受 registry pin binding，测试桥不打入发行 APK。

## 真实 Sunshine/双 AVD 验收入口

完成上面的 coordinator、registry、51协议/53路由及媒体页装配后，用同一个 `AndroidMediaView` 运行正式连接：Windows 云端交互桌面 Sunshine → Android client；另跑06 Android host → 本 client。初始720p30/H.264 SDR/stereo，30秒，至少60个不同已呈现帧。

### 双向格式手工验收矩阵（尚未执行）

按方向分别验证 Windows host→Android client、Android host→Windows client、Windows host→Windows client、Android host→Android client。每个方向先运行双方均支持的 H.264 SDR 8-bit 基线，再分别准备双方共同支持 HEVC、共同支持 AV1、以及没有高级格式交集（包括旧 H.264-only peer）的环境。自动选择应按 AV1→HEVC→H.264 取双方已探测的交集；无高级格式交集必须保持 H.264 回退。还要选取未探测的尺寸/帧率，确认它未被广告且不能启动。

每轮留存 host 与 client 的能力快照、最终 start/options、连接/编码/解码诊断和首帧记录；交叉核对 wire codec、两端实际 codec、SDR 8-bit（`bit_depth=8`、`hdr=false`）、协商宽高与 fps 完全一致。检查实际 host encoder 与 client decoder 名称，不能以请求值、GPU 名称、硬件能力标志或探测通过代替真实 session 记录。任一格式不匹配应在启动前拒绝或按可恢复失败重新协商一次 H.264；已建立会话内不得静默切换格式。

Android host 的编码探测目前只验证 configure/start 后至多四帧及首个随机访问输出，不证明该模式能持续达到公布 fps；持续帧率、真实硬件/驱动、四种平台方向和云端双机链路均须由实际设备验收，当前文档不代表这些证据已取得。

Windows fixture 必须是 OS 合成的动态窗口，包含随机 nonce、帧号、按钮计数和文本框。以 mapper 发送点击与 UTF-8 文本后，保存 host OS 观察到的值，并用返回视频 PixelCopy 再次识别该值。记录真实 decoder_name、frame callbacks、音频播放、input_expected/input_observed；不要将上述合成编码样本测试算为 Sunshine 采集闭环。

本任务没有权修改最终 registry/应用入口/配对/路由，因此该端到端步骤的启动依赖最终媒体页装配及云端 Windows 交互桌面资源；当前没有已执行的 Sunshine/双 AVD/arm64 运行证据。

## 本机允许的静态入口

仅做不运行被测程序的源码审阅、语法与静态检查。不要运行本节以前版本中涉及归档、字节一致性或哈希比对的脚本。

## 任务225云端验收要求

主代理集成本分支提交后由`media-control`执行：

1. 在云端按获批流程检查静态源码与构建产物；无需修改协议层或冻结ABI。
2. 编译x86_64 debug/androidTest与arm64 release（含R8），确认merged manifest包含
   `DecoderInitializationProvider`且debug的两个CloudMedia Activity仍在。发布源码资产与SBOM收录JCodec及上游许可证。
3. 既有`AndroidMediaSinkTest`保持原验收阈值：真实呈现≥60帧、PixelCopy图像变化、音频播放、坏AU触发needIdr、
   IDR恢复、错误codec清理、Surface销毁屏障、第二连接。测试日志应显示Moonlight的Selected AVC decoder/Configuring with format。
4. 正式Sunshine→Android链路核对`frames_decoded > 0`、`frames_presented > 0`，无旧38次recovery风暴、
   `getVuiParams/CORRUPTED`失败；保存原始frame/PTS、decoder_name、两张不同截图与logcat。
5. 事件5只计由真实呈现证实完成的帧；事件8的frames_decoded读取上游输出计数（含已解码丢帧），
   因此两者不必相等，不能将submit成功作为解码完成。采样延迟指标使用本地入队时钟。
6. 真机硬件路径及120fps目标需要真实云端设备证据；静态夹具不证明设备解码、性能或R8成功。
