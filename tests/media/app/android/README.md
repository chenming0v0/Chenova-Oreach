# Android 可信媒体入口与云端验收（任务75）

正式 Android 已向71共享 `OreachApp` 注入 `AndroidMediaPort` 与 `AndroidMediaContent`，调用独立 `android_media_*` FFI 接管65已批准的真实媒体线路。源码和静态检查已完成；本目录尚无本轮编译、JNI或真实媒体通过记录。所有构建、adb、应用、音视频与网络用例只在真正云端执行，由主集成方统一运行。

## 正式入口和调用顺序

1. 共享四导航的设备/远程协助入口查询 `requested_grant=media_session` 线路，用户确认后发送申请；host通过共享审批核对伙伴、用途并批准。
2. `MediaPlatformPort.start(MediaAuthorization)` 将 profile/route/session/peer/role/generation/grant 传入 `androidMediaTakeRoute`。Rust读取同Engine活 `AuthenticatedSessionRef`，核对当前状态并唯一领取 `RouteTransport`；不创建第二个邀请，不再次authorize。
3. host先取得唯一读者并安装GameStreamProxy，Ready后显示本次系统录屏权限。用户选择系统音频与受限输入，授权MediaProjection；前台服务创建真实桥，经同Engine registry注册CaptureId，再调用host.prepare。
4. client在authorization出现时挂载Surface，无须等待target；Rust等待manager可信offer，取得唯一acceptor/datagrams并安装MoonlightClient、AndroidSinkFactory和GameStreamProxy，再使用真实offer调用client.start。
5. start返回原样OperationAccepted；共享层消费同manager snapshot/events。仅真实FramePresented推进Streaming；host单独显示HostActive。
6. interrupt独立取消路由/offer/权限等待。Application级任务停止输入、撤销、stop、Closed、join，再注销Surface/capture。busy保留授权和Engine租约，回收成功后才能重试。

API34+使用系统默认显示 MediaProjection 配置，并等待正尺寸 `onCapturedContentResize` 回调；只有捕获区与默认显示尺寸吻合且用户启用了正式无障碍服务时才开放可映射输入，否则继续观看并关闭输入。API24–31仅显示与720p相同比例时提供受限输入；API32–33按实际全屏映射。运行时音量、全屏和PIN展示没有已实现的可用接口，因此共享控件保持禁用/空值；配对仍由可信控制流自动执行。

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

`media-control2.yml` 的 `android-host-pair` 在 GitHub-hosted Ubuntu 24.04 上创建 API34、x86_64 Google APIs 双AVD，复用同次 `android-client` 上传的正式 debug app/androidTest APK。job 固定 checkout 公开 Onexus `chenming0v0/Chenova-Onexus` SHA `76209326b6fea38a13630ea4af0454fd004111ef`，用 Rust 1.100.1 与该 SHA 自带的 Cargo.lock 构建真实 `onexus-server`。

每次 job 在独立 `$RUNNER_TEMP` 私有目录生成短期 P-256 TLS 证书，SAN 含 `10.0.2.2` 与 `127.0.0.1`。Onexus 只绑定当前 runner 的 `0.0.0.0:8443`，开启临时注册并关闭 TURN；runner 通过信任该临时证书且验证 loopback IP 的标准库 TLS context 请求 `GET /v0/health` 和真实 `POST /v0/auth/register`。两台 AVD 访问 `https://10.0.2.2:8443`，正式 Oreach verifier 对叶证书 DER SHA-256 精确 pin 后继续检查 IP SAN、有效期与 TLS 签名。

每个 job 随机生成一次性账号和强密码，逐值发送 GitHub `add-mask`，仅写入同一 job 的 `$GITHUB_ENV` 供 Android 步骤读取。账号、pin、密码、证书、key、SQLite 与服务日志不进入 workflow 源码或可下载 artifact。`cloud_pair.py` 会递归脱敏失败 trace、logcat、文件和 tar 成员；上传前另有 artifact 秘密与私有文件扫描。测试失败仍保留脱敏后的 Android 诊断证据并阻断最终 gate。

登录仅准备共享账号存储；设备注册、共享申请/批准和媒体 session 仍通过真实 app 与生产共享 UI，系统录屏/录音权限仍由 Android 系统弹窗处理。`CloudMediaRouteActivity` 只在 debug Manifest 登记，指定双AVD固定 bind/advertise；媒体与 QUIC 使用真实双端系统路径。本 job 关闭 TURN，仅验收两台 AVD 直连可达的控制面和媒体链路，不表示公共 CF/TURN 服务通过。

```bash
# 只在 media-control2.yml 的真实 GitHub-hosted android-host-pair job 中运行。
python3 -B tests/media/app/android/cloud_pair.py \
  --host emulator-5554 --client emulator-5556 \
  --advertise-ip 10.0.2.2 \
  --app-apk androidApp/build/outputs/apk/debug/androidApp-debug.apk \
  --test-apk androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk \
  --case realThirtySecondCaptureAndInputThenRestart --enable-host-accessibility
```

脚本默认 host UDP 48751、client UDP 48752，在 `10.0.2.2` 模式为两台 AVD 分别添加并最终移除 UDP 重定向，保留真实 QUIC。host API24–33 的输入用例要求先在云端启用无障碍并设横屏 1280×720 或同宽高比；API29+ 使用 `--audio` 核验真实系统播放捕获与播放头，默认静音。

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

## 正式 PhoneApp 双轮云端验收（263）

`android-host-pair` 保留原七轮，追加第八轮 `formalPhoneAppCaptureInputAndRestart`（静音、启用 host 无障碍）。runner 精确选择 `FormalMediaHostTest` 与两次 `FormalMediaClientTest`，旧入口默认仍挂 `OreachApp`。新场景通过 debug extra `uiRoot=PhoneApp` 挂载真实 `PhoneApp → UiPhoneRemoteMount → PhoneRemoteScreen → AndroidMediaContent`，复用生产平台、授权、Surface 和输入桥。

双方沿真实登录、注册、协助页、来源选择、选线、连接、核对并批准、确认批准及系统录屏授权操作。每轮要求实际首帧、至少30秒递增 nonce 像素、至少60个呈现帧和按钮/文字回环；文本经正式“键盘 → 输入法 → 发送”。客户端保持原生按下后点击“操作”，由 host 实读 `AccessibilityInputBridge.pressed` 从 true 变 false；客户端同时核对 mapper 禁用、相同 View/Surface/registry/授权及面板打开后继续呈现。客户端点击“退出远控”，核验 Surface 和授权回收、正式根退出；host 验证旧 capture/generation 拒绝、端口释放和前台服务退出，然后完整重连第二轮。

后续命令只在真实 GitHub-hosted `android-host-pair` job 内执行，复用该 job 创建的 HTTPS Onexus、临时账号、同次 APK 和双 AVD：

```bash
python3 -B tests/media/app/android/cloud_pair.py \
  --host "$ANDROID_HOST_SERIAL" --client "$ANDROID_CLIENT_SERIAL" \
  --app-apk "$app_apk" --test-apk "$test_apk" \
  --case formalPhoneAppCaptureInputAndRestart --enable-host-accessibility \
  --output "$root/formalPhoneAppCaptureInputAndRestart/audio-false"
```

`formal-source.json` 记录当前 GitHub SHA、两个 APK 和正式链路/测试源码哈希。每轮独立保留 `formal-client-<attempt>.json`、`formal-host-<attempt>.json`、两端实际按下/释放探针、PixelCopy PNG；host 的 `formal-host-rounds.json` 必须与 runner 实际启动的两个 attempt 相符。`formal_evidence.py` 从 tar 读取并核验 UI 步骤、真实操作返回、route/profile/peer/代次、像素时长和回环、面板释放与停止。缺少任一关键证据、少/多跑客户端或复用旧轮次都判失败，结果写 `formal-validation.json` 并纳入 `run-status.json`。云端失败仍保存 UI 路径、现场 XML/截图、原始 instrumentation 与脱敏归档。

本机只允许静态与文件归档夹具；新场景的 Android 编译、UI 语义定位、真实媒体与双轮回收结果，以后续云端产物为准。


### 272：操作就绪与注册请求诊断

`cloud_pair.py` 的无障碍设置采样使用每次唯一的设备XML文件，并在原30秒窗口内处理暂时缺失/无效XML。`accessibility-settings.commands.txt` 保存真实dump/cat输出，`accessibility-settings.samples.jsonl` 保存每次结果；只有有效hierarchy参与定位，最终仍检查真实服务已启用。

共享UI按文字定位后，等待最近可点击祖先和沿途节点全部enabled。线路请求保留15秒等待，确认弹窗不滚动背景页面；普通滚动查找两个方向共享总时限。`request-control-before/after.{png,xml}` 记录点击前后；`ui-action-failure.{png,xml}` 在操作失败时立即保留现场。

两种debug根的实际EnginePort调用会写入应用归档 `files/media-evidence/app/registration-requests.jsonl`。按 `registration.json` 的attempt、instance_monotonic_ms及request_id对应started/response/response_error/invalid_json/thrown记录，结合observed_at_epoch_ms排除历史文件。阶段包括引擎信息、账号验证、控制面status/register/list/sessions/listen/accept以及routes/connect；数据只含白名单错误码、时间及响应结构布尔值。它不另发请求、不重试注册，也不改变原30秒注册失败；若没有account_verify或control_register，需结合启动状态定位调用未发生的原因，不能直接判为账号无效。

下一真实hosted运行必须保持旧七轮及正式PhoneApp第八轮全部通过；静态夹具和新增诊断不改变媒体、输入、授权、停止与双轮证据门槛。
