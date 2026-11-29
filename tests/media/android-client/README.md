# Android MediaCodec/Surface/AudioTrack 云端交接

本目录提供实际生产 sink 的 JNI instrumentation、云端原生构建与样本生成入口。本机只运行 `check_sources.py` 或 `bash -n`，不得执行构建、FFmpeg、adb 或媒体测试。

## 装配前置

1. 构建 owner 在 `engine/Cargo.toml` workspace 登记 `media-api`、`media-client`、`client/android`；消费方添加 `oreach-android-media = { path = "../client/android" }`（根据实际 crate 调整相对路径）。
2. 应用初始化阶段、调用 Rust factory 之前执行 `NativeBridge.initialize()`。它通过应用 ClassLoader 加载 `liboreach_android_media.so`，JNI_OnLoad 缓存 Java 类和方法、RegisterNatives；无需修改 oreach_engine 的 JNI_OnLoad。
3. 最终 ffi owner 的统一 registry 实现固定 `register_surface/acquire_surface/unregister_surface/release_platform_pin`。JNI 注册 Surface 的入口仍属于 ffi，不能另建第二个 registry。
4. Android 构建 owner 在 `androidApp/build.gradle.kts` 添加下列源集。顶层 Cargo/Gradle、MainActivity、Manifest 本任务未改，以下片段需合入它们的 owner 范围。

```kotlin
android.sourceSets.getByName("main") {
    java.srcDir("../engine/client/android/java")
    // 原项目已有 build/generated/jniLibs 源集。
}
android.sourceSets.getByName("androidTest") {
    assets.srcDir(layout.buildDirectory.dir("generated/androidMediaTestAssets").get().asFile)
    jniLibs.srcDir(layout.buildDirectory.dir("generated/androidMediaTestJni").get().asFile)
}
```

现有 androidTest runner、junit、rules 依赖足够。实际输出仅需要 Surface 和播放设备，不增加录屏或录音权限，也不新增 Activity/service Manifest 条目。应用级会话继续使用既有前台服务；Activity 重建不能关闭整个 Engine。离开媒体页走 `surfaceDestroyed` 的媒体停止路径；应用整体后台策略由既有 SessionController/前台服务决定。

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

`NativeSinkFactory::create(surface, context, options, events)` 消费现有51接口，自动根据 `options.audio == Muted` 设置静音；video/audio 表只交51。回调 context/版本/大小按45固定合同校验。只公布 H.264 SDR8，HEVC/AV1/HDR 返回 unsupported。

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

Windows fixture 必须是 OS 合成的动态窗口，包含随机 nonce、帧号、按钮计数和文本框。以 mapper 发送点击与 UTF-8 文本后，保存 host OS 观察到的值，并用返回视频 PixelCopy 再次识别该值。记录真实 decoder_name、frame callbacks、音频播放、input_expected/input_observed；不要将上述合成编码样本测试算为 Sunshine 采集闭环。

本任务没有权修改最终 registry/应用入口/配对/路由，因此该端到端步骤的启动依赖最终媒体页装配及云端 Windows 交互桌面资源；当前没有已执行的 Sunshine/双 AVD/arm64 运行证据。

## 本机允许的静态入口

```bash
python tests/media/android-client/check_sources.py --dependency-path <python-wheel-directory>
bash -n tests/media/android-client/cloud_instrumentation.sh
```

依赖为 Python 预编译 wheels：tree-sitter、tree-sitter-java/kotlin/cpp/rust。检查包括源文件语法、LF/BOM/空白、17个 JNI 描述符和3个冻结 ABI 入口；它不运行 Java/C++/Rust、FFmpeg 或 Android 媒体。
