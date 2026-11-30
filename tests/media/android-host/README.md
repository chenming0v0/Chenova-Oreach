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

矩阵历史覆盖目标：API24（横屏16:9输入）、API29（同上，播放音频）、API32/33（任意默认显示比例letterbox输入）；API34+使用默认显示配置，只有系统回报正尺寸 `onCapturedContentResize`、捕获与显示尺寸匹配且用户启用了无障碍服务时才允许真实输入。无法映射时继续观看并关闭输入。双端 hosted job 当前使用 API34 x86_64 AVD；这不代表 API24/29/32/33 或 arm64 已运行。

必跑异常：拒绝录屏、授权后立即停止、API34重复消费、旋转后需要新授权、无障碍关闭、断线、再次启动、受保护内容黑屏/不可采集结果。API29+系统音频用允许捕获的播放源，另测拒绝RECORD_AUDIO与不允许捕获的源应用；muted状态必须显示audio_source=none且capture计数为0。

## 5. 证据索引

由真实harness生成JSON，再运行 `python tests/media/android-host/verify_evidence.py <run>/evidence.json`。该脚本只核验索引、SHA256、30秒时间跨度、nonce/帧序、输入前后结果和必需用例记录；签字前仍要人工审阅原始录像/截图。不得手填passed、合成截图或伪造计数。

字段约定：`schema_version=1`、`capture_source=android_media_projection`、`client_decode_source=moonlight_common_c`、`duration_ms`、`nonce`；`artifacts[]`每项含`path/sha256/kind`。kind包括system-consent-video/client-render-video/host-ui-events/native-log/device-metadata/client-screenshot。`presented_samples[]`含source=client_rendered_pixels、nonce、frame_index、monotonic_ms、screenshot；`input_results[]`含kind(button/text)、source=host_application_observation、transport=gamestream、nonce、before/expected/observed、artifact。`cases`包含脚本列出的8个必跑case，每项status与artifacts。`stop`含closed/old_capture_id_rejected/old_generation_input_rejected布尔。完整闭环证据索引适用于实际输入映射可用的平台；API34+只有在观察到系统resize且捕获/显示尺寸吻合时才纳入输入闭环，明确仅观看的场景仍使用独立证据记录。

当前没有产生完整验收证据JSON、APK、SO或运行成功记录。`media-control2.yml` 的 `android-host-pair` 在 GitHub-hosted Ubuntu 24.04 上使用同次 `android-client` job 的正式 debug app/androidTest APK，启动两台 API34 x86_64 Google APIs AVD，并调用 `tests/media/app/android/cloud_pair.py` 执行真实双端用例。host 端通过 Android 系统无障碍设置页面启用 `RemoteAccessibilityService`；MediaProjection 授权与停止、RECORD_AUDIO 撤销/请求、旋转、MediaCodec 和 AudioTrack 均由真实系统路径完成。

运行前须在 `Chenova-Oreach` 仓库配置以下 Actions 项。密码、PIN和用户名使用 repository secrets；控制面 HTTPS 地址使用 repository variable。缺配置、AVD启动失败、系统用例失败或必需证据缺失都会以非零状态阻断 `windows-media-gate`，并上传可收集的失败诊断。

| 名称 | 类型 | 用途 |
|---|---|---|
| `OREACH_MEDIA_TEST_PASSWORD` | Secret | 临时双端控制面账号密码 |
| `CONTROL_PIN` | Secret | 控制面证书 SHA-256 pin |
| `CONTROL_USER` | Secret | 临时双端控制面用户名 |
| `OREACH_MEDIA_CONTROL_URL` | Variable | GitHub-hosted runner 与两个AVD都可访问、证书有效的外部 HTTPS 控制面 URL |

hosted workflow 先以录音权限拒绝状态验证30秒真实画面和GameStream输入，再允许系统播放捕获并通过真实 AudioTrack 播放头门槛；然后分别执行旋转像素点击、框架 Projection stop/owner 回收、录屏拒绝、权限等待取消和API34重复token拒绝。每个场景保存双端 instrumentation、完整 logcat、设备信息、screenrecord、应用私有 evidence/fixture tar、run/SHA/API/ABI/build fingerprint/APK SHA、退出码和 SHA-256。失败场景仍执行清理并收集能取得的证据。

GitHub-hosted runner 同时运行两台 AVD 的资源和配额稳定性尚无实测。workflow 要求 KVM，AVD启动最长等待六分钟，整体job限时150分钟；启动或资源失败会保留失败状态并阻断 gate。当前工作流不会启动Onexus控制面服务，必须提供已经运行且可从runner和两个AVD访问的外部HTTPS地址。x86_64 AVD 结果不覆盖 arm64 真机行为或正式发布环境。
