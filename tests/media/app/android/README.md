# Android 可信媒体入口与云端验收（任务75）

正式 Android 已向71共享 `OreachApp` 注入 `AndroidMediaPort` 与 `AndroidMediaContent`，调用独立 `android_media_*` FFI 接管65已批准的真实媒体线路。源码和静态检查已完成；本目录尚无本轮编译、JNI或真实媒体通过记录。所有构建、adb、应用、音视频与网络用例只在真正云端执行，由主集成方统一运行。

## 正式入口和调用顺序

1. 共享四导航的设备/远程协助入口查询 `requested_grant=media_session` 线路，用户确认后发送申请；host通过共享审批核对伙伴、用途并批准。
2. `MediaPlatformPort.start(MediaAuthorization)` 将 profile/route/session/peer/role/generation/grant 传入 `androidMediaTakeRoute`。Rust读取同Engine活 `AuthenticatedSessionRef`，核对当前状态并唯一领取 `RouteTransport`；不创建第二个邀请，不再次authorize。
3. host先取得唯一读者并安装GameStreamProxy，Ready后显示本次系统录屏权限。用户选择系统音频与受限输入，授权MediaProjection；前台服务创建真实桥，经同Engine registry注册CaptureId，再调用host.prepare。
4. client在authorization出现时挂载Surface，无须等待target；Rust等待manager可信offer，取得唯一acceptor/datagrams并安装MoonlightClient、AndroidSinkFactory和GameStreamProxy，再使用真实offer调用client.start。
5. start返回原样OperationAccepted；共享层消费同manager snapshot/events。仅真实FramePresented推进Streaming；host单独显示HostActive。
6. interrupt独立取消路由/offer/权限等待。Application级任务停止输入、撤销、stop、Closed、join，再注销Surface/capture。busy保留授权和Engine租约，回收成功后才能重试。

API34+保留真实仅观看，UI说明无法确认全屏输入坐标并禁用输入。API24–31仅显示与720p相同比例时提供受限输入；API32–33按实际全屏映射。运行时音量、全屏和PIN展示没有已实现的可用接口，因此共享控件保持禁用/空值；配对仍由可信控制流自动执行。

host系统权限控件位于共享页面上方：71目前只为client调用mediaContent，Android在此接系统权限，不另建邀请页面。旧 `AndroidMediaPanel` 与 `PendingAndroidMediaIntegration` 已移除。

## FFI、JNI和所有权

`engine/ffi/src/android_assembly/api.rs` 导出：

| Rust | 生成Kotlin | 用途 |
|---|---|---|
| `configure_platform_android(native_directory, private_directory, secrets)` | `configurePlatformAndroid` | Application可信初始化 |
| `android_media_take_route(binding) -> u64` | `androidMediaTakeRoute -> ULong` | 核对真实批准并唯一接管route |
| `android_media_status(authorization_id)` | `androidMediaStatus` | 复用MediaAuthorizationView |
| `android_media_start(authorization_id, options, surface_id)` | `androidMediaStart` | 返回OperationAccepted JSON |
| `android_media_interrupt(authorization_id)` | `androidMediaInterrupt` | 并发撤销及唤醒 |
| `android_media_release(authorization_id)` | `androidMediaRelease` | stop/Closed/路由join，失败保留所有者 |
| `android_media_is_authorized(authorization_id, media_id, generation, platform_token)` | `androidMediaIsAuthorized -> Boolean` | 活引用、lease、token及实际HostPrepare上下文检查 |

`AndroidMediaRouteBinding` 字段顺序：profile_id、route_id、session_id、peer_device_id、peer_public_key、role:PlatformMediaRole、generation:u64、grant。它仅用于匹配当前Engine授权。core未公开profile/role getter，这两个字段和generation由同Engine状态补齐核对，状态读取前后均校验活引用；isAuthorized完全不读取JSON。媒体上下文尚未绑定时只允许0/0做真实Projection登记；绑定后必须精确匹配media/generation。

新 `HostCaptureBridge.capabilitiesForPreparation(): String` 通过本机MediaCodecList查询实际H264 Surface编码能力，解决native host在prepare之前available=false的装配循环。它只接受已授权、未消费的真实bridge；prepare仍需实际configure/start与listener-ready。JNI经统一registry短期pin调用，未新增公共C ABI。

MediaBindings将配对秘密存入已有Keystore SecretStore，namespace为 `profile/<profile-id的base64url>/gamestream/v1/...`。host的证书/配对state放在应用私有 `noBackupFilesDir/media-v1/host`。profile退出导致原lease失效，旧回调不能沿用。

媒体路径来自本APK `BaseDexClassLoader.findLibrary`，保留 `/base.apk!/lib/<ABI>` 原路径；不canonicalize、不复制媒体DSO。沿67顺序：host → NativeBridge.initialize(client JNI) → oreach_engine → registry shim。只有TS按原有SHA256私有提取规则处理。R8现有HostCaptureBridge public保留规则覆盖新增JNI方法。

## 主集成方manifest补丁

将下面项目加入 `engine/ffi/Cargo.toml` **已有** `[target.'cfg(target_os = "android")'.dependencies]` 表，保留jni；不要新增重复表：

```toml
base64.workspace = true
oreach-media-client = { path = "../media-client" }
oreach-media-transport = { path = "../media-transport" }
oreach-android-media = { path = "../client/android" }
oreach-host-android = { path = "../host/android" }
tokio = { workspace = true, features = ["sync"] }
```

当前根workspace已包含这些成员。主集成方在云端更新Cargo.lock、生成同版本UniFFI绑定，再执行--locked构建。`oreach-host-android/build.rs`需要每ABI真实 `liboreach_android_host.so` 所在目录 `OREACH_ANDROID_HOST_LIB_DIR`。按任务边界，本轮未修改Cargo、锁、workflow或原Windows assembly。

## 云端构建

在Chenova-Oreach仓库根、真正GitHub hosted环境执行：

```bash
# 前置：合入上述manifest条目并在云端更新lock；68构建真实所有native库。
OREACH_ANDROID_HOST_LIB_DIR="$NATIVE_STAGING/x86_64" \
  cargo check --locked --manifest-path engine/Cargo.toml -p oreach-ffi --target x86_64-linux-android
OREACH_ANDROID_HOST_LIB_DIR="$NATIVE_STAGING/arm64-v8a" \
  cargo check --locked --manifest-path engine/Cargo.toml -p oreach-ffi --target aarch64-linux-android

ABI=x86_64 NATIVE_STAGING="$RUNNER_TEMP/native-staging" \
BINDGEN="$GITHUB_WORKSPACE/engine/target/release/oreach-bindgen" \
MEDIA_TEST_JNI="$RUNNER_TEMP/media-test-jni" \
  bash tests/media/app/android/cloud_build_check.sh
```

对应Rust链接器/NDK配置沿云端构建环境。staging需包含同ABI `liboreach_engine.so`、`liboreach_android_host.so`、`liboreach_android_media.so`、`liboreach_media_client.so`、`liboreach_tsnet.so` 和同NDK `libc++_shared.so`。script生成实际Kotlin绑定、sink测试样本及允许捕获的音频夹具，再编译debug与androidTest APK；arm64换ABI，release还需验证R8/JNI和16KB ELF/ZIP对齐。脚本不构造空SO补位。

## 正式控制面双设备harness

云端先准备两个可达设备/双KVM AVD，以及真实Onexus HTTPS控制面和临时测试账号。两端同账号登录，独立真实Engine身份；证书SAN与访问地址一致，pin为确认的SHA256。登录仅准备共享账号存储，申请和批准均点击生产共享UI。`CloudMediaRouteActivity`只在debug Manifest登记，指定双AVD固定bind/advertise，其余使用生产port与共享页面。

```bash
# 密码由云端机密环境提供，脚本不打印。
export OREACH_MEDIA_TEST_PASSWORD
python3 tests/media/app/android/cloud_pair.py \
  --host emulator-5554 --client emulator-5556 \
  --advertise-ip 10.0.2.2 \
  --control-url https://10.0.2.2:8443 --control-pin "$CONTROL_PIN" \
  --control-user "$CONTROL_USER" \
  --app-apk androidApp/build/outputs/apk/debug/androidApp-debug.apk \
  --test-apk androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk \
  --case realThirtySecondCaptureAndInputThenRestart
```

控制面需监听云端AVD可达接口；自签证书应包含10.0.2.2 SAN。脚本默认host UDP48751、client UDP48752，在10.0.2.2模式为两AVD分别添加并最终移除重定向，保持真实QUIC。其他设备使用其实际通告IP及可达网络。host API24–33输入用例先在云端手动启用无障碍，并设横屏1280×720或同宽高比；API29+增加 `--audio` 核验实际系统捕获和播放头，默认静音。

`--case`：

| 用例 | 检查 |
|---|---|
| `realThirtySecondCaptureAndInputThenRestart` | API24–33动态nonce/递增帧号持续30秒，GameStream按钮和文本返回像素，停止及新CaptureId重启 |
| `realThirtySecondViewOnly` | API34+搭配 `--view-only`，真实画面，原生输入请求拒绝 |
| `deniedConsentNeverBecomesReady` | 真实系统拒绝，无CaptureId、无首帧 |
| `cancelPermissionWaitRejectsOldSession` | 真实录屏弹窗打开时取消，随后同意仍不启动采集；旧授权和重复start拒绝 |
| `duplicateRouteRejectsWrongTokenAndGeneration` | 真实活动host同route重复领取、重复start、错误token/generation均拒绝；正确上下文通过 |
| `consentStopAndRotation` | 实际旋转撤销，需要新录屏授权 |
| `consumedApi34ConsentCannotCreateAnotherDisplay` | 已消费真实bridge再次prepare被拒绝 |
| `accessibilityLossAndDisconnectRelease` | 真实disableSelf后另一端输入引发失败、断开回收 |
| `protectedContentIsReportedFromObservedPixels` | 普通nonce窗口先被看到，再对FLAG_SECURE窗口做PixelCopy实测 |

停止证据核对同一registry旧ID拒绝、旧generation输入拒绝、TCP/UDP端口释放、ProjectionService退出。权限取消要求interrupt在2秒内返回，回收等待有超时并保留失败。

脚本只转移 `request-ready.json`、fixture坐标与真实观察文件；点击/文本经客户端正式mapper→media.input→GameStream，host不使用adb修改目标控件。保留两端录像、logcat、JUnit、PixelCopy PNG、host监听器观察、host采集及client播放统计、授权边界/停止结果、文件SHA256。失败也收集证据；逐个要求 `OK (1 test)`，不能以adb零退出码判成功。

Windows↔Android沿相同正式控制面入口；Windows另一端须提供真实动态窗口与观察驱动，不能再传旧手动mediaInvitation代替route。arm64需要真正云端设备；双x86_64 AVD结果不覆盖它。

## 仅静态检查

```bash
python -B tests/media/app/android/check_static.py \
  --dependency-path /绝对路径/语法解析包 --output /绝对路径/static75.json
rustfmt --edition 2021 --config skip_children=true --check \
  engine/ffi/src/android_assembly/*.rs engine/ffi/src/lib.rs \
  engine/ffi/src/platform/android.rs engine/ffi/src/platform/registry.rs
bash -n tests/media/app/android/cloud_build_check.sh androidApp/ci/run-smoke.sh
git diff --check -- androidApp engine/ffi/src/lib.rs engine/ffi/src/platform \
  engine/ffi/src/android_assembly tests/media/app/android
```

解析包：tree_sitter及其Kotlin/Java/C++/Rust grammar。checker检查新增未跟踪文件、XML/Python AST、UTF-8/LF、冻结ABI、七个Android导出、唯一transport领取和isAuthorized直接校验。语法检查不进行Rust/Kotlin类型检查、链接或应用运行。完整变更、精确接口及静态证据见 `control2/reports/75-android-trusted-media-route.md`。
