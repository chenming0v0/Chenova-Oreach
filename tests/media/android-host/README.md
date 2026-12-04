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
- 录像同时覆盖系统授权、客户端呈现和输入反馈；截图/录像提取的nonce、帧号关联同一运行。默认client协商720p30/8000kbps、H264、Rec.709 limited（encoderCscMode=2），音频按真实能力；352增量用例验证非默认网络预算及设备支持的精确帧率。固定H264文件、测试生成码流仅能用作封装/协议局部验证。
- 停止后验证CaptureId失效、旧generation输入被拒绝、前台服务退出、端口释放，重新授权第二次可启动。

矩阵历史覆盖目标：API24（横屏16:9输入）、API29（同上，播放音频）、API32/33（任意默认显示比例letterbox输入）；API34+使用默认显示配置，只有系统回报正尺寸 `onCapturedContentResize`、捕获与显示尺寸匹配且用户启用了无障碍服务时才允许真实输入。无法映射时继续观看并关闭输入。双端 hosted job 当前使用 API34 x86_64 AVD；这不代表 API24/29/32/33 或 arm64 已运行。

必跑异常：拒绝录屏、授权后立即停止、API34重复消费、旋转后同VD与坐标映射、无障碍关闭、断线、再次启动、受保护内容黑屏/不可采集结果。API29+系统音频用允许捕获的播放源，另测拒绝RECORD_AUDIO与不允许捕获的源应用；muted状态必须显示audio_source=none且capture计数为0。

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


## 352：首次协商增量验收接线

本机仅可运行`python -B tests/media/android-host/test_stream_config.py`及上面的静态脚本。新用例没有本机Android运行结果。父集成负责workflow/dispatch和以下明确名单的接线，并检查JUnit实际执行、0 skip；既有13轮host-pair、音量、PiP、30秒重连、系统撤销和重复consent全部保留。

| 类型 | 完整类/方法 | 必要参数与断言 |
| --- | --- | --- |
| 独立instrumentation | `io.github.chenming0v0.oreach.android.media.AndroidStreamConfigurationTest`，7项 | 默认v1、冻结14000与next隔离、不可拼接包络、精确decoder、旧key/offer拒绝、预算/预设拒绝、真实本机decoder声明；不需要host配对 |
| 独立instrumentation | `io.github.chenming0v0.oreach.android.media.host.StreamConfigurationHostTest`，2项 | 实际设备声明/同一codec/高档限速通路/低源刷新率拒绝和码率无clamp；无需Projection |
| 几何回归 | `io.github.chenming0v0.oreach.android.media.host.DisplayInputGeometryTest`，4项 | 横竖/四边/中心/黑边、API24–31同宽高比、API34未知/部分区域、不同video尺寸与revision |
| 双端host | `io.github.chenming0v0.oreach.android.media.host.StreamConfigurationHostSystemTest#realInitialConfigurationKeepsCaptureAndDisplay` | `streamFps=30 streamBitrateKbps=14000`，与下行配对；CaptureId/Projection/VD/displayId保持、create次数=1、revision=2、归一后码率、首IDR、真实30秒点击/文本像素；高档能力设备另跑实际支持的60/90/120/144 |
| 双端client | `io.github.chenming0v0.oreach.android.media.StreamConfigurationClientSystemTest#realConfiguredClient` | 同上；复用原MediaClientUserPathTest全过程；播放中saveNextStart/changeCurrent保持同注册Surface与持续呈现 |
| 正式Phone双端 | host同上并加`formal=true`；client改`StreamConfigurationClientSystemTest#realFormalConfiguredClient` | 使用既有正式Phone网络编排/fixture文件/停止命令；保留正式输入和30秒像素门槛 |
| 系统撤销host | `StreamConfigurationHostSystemTest#frameworkStopDuringInitialConfiguration` | `revokeStage=input_paused`在普通AVD；非默认模式设备分别为`detached/before_codec/codec_started/before_attach/attached`，阶段未执行即失败 |
| 系统撤销client | `StreamConfigurationClientSystemTest#realConfiguredPeerForRevocation` | `expectNoMedia=true streamFps=<本轮实际支持值>`，复用MediaPeerFaultPathTest，真实首帧为0且confirmed为空 |

所有类名前缀以表中完整包名为准。独立三类合计13项；系统类须按方法单独运行，不能将需要两台设备及参数的类直接加入无配对的独立名单。双端继承现有`mediaPeerKey/mediaTarget/attempt/bindAddress/advertiseIp/audio`和真实账号配置，不能以本地生成流替代。host测试直接构造现有ProductionHostDeviceHarness，原HostSystemTests仍使用`hostHarness=io.github.chenming0v0.oreach.android.media.app.ProductionHostDeviceHarness`。

编排建议：先运行默认8000的完整旧矩阵，再运行新批准连接14000（先audio=false，再audio=true），然后依据本轮设备mode_evidence选择非默认fps。低刷新/无高档AVD执行声明拒绝与14000正例，不强改设备声明。正式Phone按既有formal编排转交`fixture.json/client-observation.json/peer-command.json/peer-observation.json`；新增类只改变启动偏好与观测。多轮来源仍绑定同SHA/APK/run/attempt。

ProductionHostDeviceHarness在准备与真实返回帧完成后新增`stream-configuration-prepared.json`和`stream-configuration-streaming.json`，含原attempt/CaptureId、Projection/VD身份、displayId、VD创建计数、源刷新率、bootstrap/current encoder实例、revision、configured、首IDR PTS/单调时钟、可用的输出format字段。新客户端wrapper还核对冻结的submittedPreference与持续呈现/同Surface，confirmed保持null。编码目标是RTSP扣除FEC/音频/开销后的数值，不把14000预算直接当encoder码率。

重配阶段observer在系统撤销测试启动consent前安装，只调用框架MediaProjection.stop；回收结束再次configure必须拒绝。detach/新codec/attach阶段要求真实非默认模式，因此低档AVD上不dispatch这些阶段，不能使用assumption skip补绿。仍须复跑Surface丢失、deny/cancel、system PiP同Surface、音频muted/stereo/会话音量、拖动旋转后实际点击反馈及30秒stop→新批准重连。

374已在真实getMediaProjection/createVirtualDisplay调用前后记录独立capture trace，并在debug应用保存逐事件JSONL和logcat；计数由这些事件核验。最终APK/R8须解析configureStream私有JNI`(IIII)Ljava/lang/String;`，readVideo metadata为long[3]，C ABI仍10项。

真实120/144吞吐按350第10节的真机双轮/固定12秒窗口执行，记录源新帧、编码PTS、传输、解码、呈现与显示合成trace；ConfigureAccepted和首IDR不等于持续吞吐。S1远端动态切换/确认消息及高刷新真机资源由父集成后续提供。


## 374：已接入工作流的配置验收

`android-client`在构建前保存同SHA源码方法清单，构建后绑定APK与每个JNI库的SHA256；`cloud_instrumentation.sh`从`instrumentation_contract.py`取得类名单，并逐方法检查开始/结束状态、实际总数、runner正常结束与0 skip。当前13类59项，含原10类46项、AndroidStreamConfigurationTest 7项、StreamConfigurationHostTest 2项及DisplayInputGeometryTest 4项。数量从选中的类体动态提取，忽略同文件未选中的系统测试类；原有类新增方法会自动纳入，重复类/方法明确失败。

`android-host-pair`保留原13轮，在其后调用`tests/media/app/android/stream_suite.py run`执行：

| 场景 | 音频 | host准确方法 | client准确方法 | 批准与预算 |
| --- | --- | --- | --- | --- |
| `realFormalStreamConfiguration` | muted | `host.StreamConfigurationHostSystemTest#realFormalConfigurationAndRestart` | `StreamConfigurationClientSystemTest#realFormalConfiguredClient` | 完整8000/30秒→正式UI停止→新批准14000/30秒 |
| `realFormalStreamConfiguration` | stereo | 同上 | 同上 | 同上，真实捕获/播放音频均增长 |
| `realStreamConfigurationStop` | muted | `host.StreamConfigurationHostSystemTest#frameworkStopDuringInitialConfiguration` | `StreamConfigurationClientSystemTest#realConfiguredPeerForRevocation` | 14000、720p30，`revokeStage=input_paused`、`expectNoMedia=true` |

上述类统一前缀`io.github.chenming0v0.oreach.android.media.`。每轮身份准备也严格检查`app.MediaClientUserPathTest#identity`。三个场景共8次配置系统方法执行（host3/client5），另有6次身份方法；单机59项与系统测试分开计算。`stream_pair.py`只转移当前attempt的fixture/正式输入观察，客户端前轮正常退出并完成源方法检查后才允许下一轮。

配置场景参数包含`sourceSha/runId/runAttempt/appApkSha256/testApkSha256/streamCase`，来源由同run的APK producer manifest核验后传入。host每次发布真实request-ready时提供新attempt和本轮预算，client在正式连接前通过既有平台port保存偏好。保存后的revision与本次submitted匹配；播放中保存next并请求Unsupported当前修改后，原target/Surface仍登记且呈现计数递增，confirmed保持null。

严格结果校验由`stream_evidence.py`执行，随后suite再次从原始文件核验：

- `stream-configuration-<attempt>-prepared/streaming/closed.json`按批准分别保留，含CaptureId、上下文、bootstrap/current encoder、config revision、输出format可用字段、首IDR、真实音频计数和mode_evidence。
- `capture-system-<trace-id>.jsonl`直接来自系统调用点，要求getMediaProjection与createVirtualDisplay各一次且返回同一Projection/VD身份；bootstrap为revision1，首次配置为revision2。普通码率轮保持同encoder实例，同一trace内停止后不能出现迟到attach/configure成功。
- `OreachStreamTrace`原始logcat记录RTSP归一后的实际width/height/fps/encoder_bitrate_kbps/revision，以及幂等prepare_display次数。码率必须逐字段等于JNI请求、已配置codec观察和同批准的native记录；不从8000/14000预算推算替代真实值。
- 正式Phone继续复用原双轮证据检查：实际根/批准/route、30秒返回像素、真实按钮与文本、面板同Surface、输入释放/恢复、完整停止和新批准；muted采集/播放为0，stereo两端实际音频至少48000帧。
- 系统停止须在input_paused后观察真实Projection.stop与框架onStop，旧CaptureId/输入/重配被拒绝，客户端0呈现并关闭。该场景不要求AVD支持高mode。

构建或前置失败时保留source/run/attempt、producer manifest、APK及JNI哈希；设备路径失败仍走原finally收集logcat、录屏、应用JSON/JSONL、层级XML、原始instrumentation及生成的逐方法JUnit XML。新增源码与APK快照保存在host-pair归档的`stream-configuration/`，各场景runner退出码与复核结果位于其`suite-status.json`。该入口失败使原host-pair步骤失败；Windows、scan和最终汇总块未改。

`test_stream_configuration.py`是CI实际调用的文件/内存反例，不计Android执行。它覆盖方法清单扩展/重复、失败/skip/错方法/缺结果、trace缺失与旧身份、停止后附着、错误归一码率、Surface/首IDR/音频、两轮预算和缺客户端等拒绝条件。实际设备是否通过以同候选SHA的新run原始产物为准。

非默认mode的detach/codec/attach各阶段系统停止，以及120/144持续吞吐，单列`pending_hardware`。设备不支持的模式由实际mode_evidence注明原因，不dispatch成skip，也不计作已通过高帧率测试；真实高刷新硬件验收仍按350的固定窗口执行。
