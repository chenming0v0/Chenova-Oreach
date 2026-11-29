# Android host 云端验收

本目录没有已运行的媒体成功结果。只在真正 GitHub 云端/KVM AVD或连接到云端执行环境的arm64设备进行构建、安装与媒体测试；禁止在hei1491执行下面的构建/adb命令。静态脚本可以在本机读取源码和外部scratch副本。

## 1. 静态源码检查

Python >=3.11；语法树模块使用预编译的tree-sitter、tree-sitter-cpp/java/rust/kotlin wheel。此脚本只做Python AST、JSON/TOML/XML、LF/BOM、声明/导出名、JNI绑定文本、语法树以及固定SHA补丁应用检查，不做C++/Rust类型检查。

```bash
PYTHONDONTWRITEBYTECODE=1 python tests/media/android-host/check_static.py \
  --sunshine "$MEDIA_SOURCES/sunshine" --scratch "$RUNNER_TEMP/host-static"
```

## 2. 云端构建与符号验证

任务68已在 `media-control2.yml` 的 `android-dependencies` 双ABI矩阵接入 `scripts/media/android_dependencies.py`：按公共锁下载，构建静态PIC Boost1.92、OpenSSL/curl、Opus、ENet、nlohmann_json，并使用NDK真实configure生成FFmpeg公共头。NDK28.2.13676358/API24、JDK21。host的CMake启用官方libc++实验运行库、10入口导出和16KiB对齐，保存完整链接日志/map及来源包。实际编译与运行结果以新云端run为准。

如在已准备依赖的云端单独重跑下面的host入口，`HOST_DEPS/<abi>/include/opus/opus_multistream.h`、`lib/libenet.a`、`lib/libopus.a` 必须存在。`MEDIA_SOURCES` 指向已验证快照的 `sources`，`HOST_SUNSHINE_SOURCE` 指向同快照的 `prepared/sunshine-android-base`，不能传入已打Windows补丁的Sunshine树。

```bash
export HOST_SUNSHINE_SOURCE="$MEDIA_SNAPSHOT/prepared/sunshine-android-base"
export MEDIA_SOURCES="$MEDIA_SNAPSHOT/sources"
export HOST_OUTPUT="$RUNNER_TEMP/android-host-build"
mkdir -p "$HOST_OUTPUT"
bash tests/media/android-host/cloud_build.sh
```

脚本保存两ABI configure/build日志、动态符号、DT_NEEDED/LOAD信息，构建真实DSO和未准备句柄ABI smoke，运行纯JVM AVC封装测试。链接失败时保留具体编译单元、原始未解析符号和依赖路径，修复后再继续；不把编译失败替换成空hook。

root workspace接入crate后，在对应交叉工具链环境执行：

```bash
OREACH_ANDROID_HOST_LIB_DIR="$HOST_OUTPUT/x86_64" \
  cargo check --locked --target x86_64-linux-android -p oreach-host-android
OREACH_ANDROID_HOST_LIB_DIR="$HOST_OUTPUT/arm64-v8a" \
  cargo check --locked --target aarch64-linux-android -p oreach-host-android
./gradlew :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest
```

如果公共任务改变了Gradle应用模块名，由07使用实际目标名；不要在本任务目录创建替代主工程。

## 3. A阶段真实库启动与配对

媒体workflow的 `android-abi` job 已接入 `scripts/media/android_runtime.py`，用于在GitHub hosted API34 x86_64 AVD上加载同次完整包并运行host/protocol ABI。包内ABI程序名为 `host-abi-smoke`；单独 `cloud_build.sh` 的程序名为 `abi-smoke`。两者都不计作MediaProjection或配对成功。

在云端已启动的AVD（serial示例由runner提供）单独执行局部ABI测试：

```bash
adb -s "$HOST_SERIAL" push "$HOST_OUTPUT/x86_64/abi-smoke" /data/local/tmp/oreach-host-abi
adb -s "$HOST_SERIAL" push "$HOST_OUTPUT/x86_64/liboreach_android_host.so" /data/local/tmp/
adb -s "$HOST_SERIAL" push "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/x86_64-linux-android/libc++_shared.so" /data/local/tmp/
adb -s "$HOST_SERIAL" shell 'chmod 700 /data/local/tmp/oreach-host-abi'
adb -s "$HOST_SERIAL" shell 'LD_LIBRARY_PATH=/data/local/tmp /data/local/tmp/oreach-host-abi /data/local/tmp/liboreach_android_host.so'
```

这仅验证DSO加载、10入口、短buffer、无授权能力、未prepare句柄stop/destroy及旧句柄拒绝。真实listener-ready测试必须在装配App通过系统授权后调用公共HostBackend.prepare：核对loopback B/B-5/B+21 TCP与B+9/B+10/B+11 UDP实际持有、协议serverinfo/applist返回Android Screen、01经Oreach路由完成真实pair.prepare→armed→密码验证。保存握手状态和证书指纹，日志禁止记录PIN/私钥。

再运行：占用某端口导致prepare失败后可完整stop；同时prepare第二host返回busy且stop第二句柄不影响第一host；PIN等待中cancel/stop立即打断；未配对host重启UUID/证书稳定；错误PIN不产生成功verified；重复attempt和多pending明确拒绝。不得仅抓到监听端口就宣布媒体闭环。

## 4. B/C阶段双AVD与真实系统输入

00在测试源码可见的classpath中实现 `HostDeviceHarness`，接入正式Activity/registry/SessionManager和另一端05。测试文件 `androidApp/src/androidTest/.../media/host/HostSystemTests.kt` 用instrumentation参数 `hostHarness` 反射加载真实装配类。当前交付的是固定测试契约和断言；主入口、registry接线与跨设备驱动属于00/07，未接入时测试会失败，不静默跳过。

```bash
adb -s "$HOST_SERIAL" shell am instrument -w \
  -e hostHarness "$REAL_HOST_HARNESS_CLASS" \
  -e class io.github.chenming0v0.oreach.android.media.host.HostSystemTests \
  "$TEST_APPLICATION_ID/androidx.test.runner.AndroidJUnitRunner"
```

harness必须遵循：

- 通过UIAutomator点击真实系统录屏授权框；测试拒绝与同意。不能伪造结果Intent或绕过MediaProjection。
- 测试Activity绘制随机nonce、持续递增frame number、可点击按钮和普通EditText；动态内容来自真实界面。另一端使用正式common-c/MediaCodec呈现，读取真实呈现画面至少31秒。
- 客户端通过GameStream输入改变host按钮与文本；host应用观察日志记录修改前后和nonce。禁止由host侧adb tap/setText代替网络输入。
- 录像同时覆盖系统授权、客户端呈现和输入反馈；截图/录像提取的nonce、帧号关联同一运行。client固定协商720p30、H264、Rec.709 limited（encoderCscMode=2）、stereo；其他参数明确拒绝。固定H264文件、测试生成码流仅能用作封装/协议局部验证。
- 停止后验证CaptureId失效、旧generation输入被拒绝、前台服务退出、端口释放，重新授权第二次可启动。

矩阵：API24（横屏16:9输入）、API29（同上，播放音频）、API32/33（任意默认显示比例letterbox输入）；API34及当前target API（仅观看，确认input=false和输入拒绝、重复token失败）。在两个KVM AVD跑Android→Android，再Windows client→Android host，最后云端连接的arm64真机。API34+全套输入不是本轮已实现能力，不能把仅观看用例计为输入通过。

必跑异常：拒绝录屏、授权后立即停止、API34重复消费、旋转后需要新授权、无障碍关闭、断线、再次启动、受保护内容黑屏/不可采集结果。API29+系统音频用允许捕获的播放源，另测拒绝RECORD_AUDIO与不允许捕获的源应用；muted状态必须显示audio_source=none且capture计数为0。

## 5. 证据索引

由真实harness生成JSON，再运行 `python tests/media/android-host/verify_evidence.py <run>/evidence.json`。该脚本只核验索引、SHA256、30秒时间跨度、nonce/帧序、输入前后结果和必需用例记录；签字前仍要人工审阅原始录像/截图。不得手填passed、合成截图或伪造计数。

字段约定：`schema_version=1`、`capture_source=android_media_projection`、`client_decode_source=moonlight_common_c`、`duration_ms`、`nonce`；`artifacts[]`每项含`path/sha256/kind`。kind包括system-consent-video/client-render-video/host-ui-events/native-log/device-metadata/client-screenshot。`presented_samples[]`含source=client_rendered_pixels、nonce、frame_index、monotonic_ms、screenshot；`input_results[]`含kind(button/text)、source=host_application_observation、transport=gamestream、nonce、before/expected/observed、artifact。`cases`包含脚本列出的8个必跑case，每项status与artifacts。`stop`含closed/old_capture_id_rejected/old_generation_input_rejected布尔。完整闭环证据索引用于API24–33；API34+仅观看证据单独记录，不送入完整输入核验器。

当前没有产生上述证据JSON、APK、SO或运行成功记录。
