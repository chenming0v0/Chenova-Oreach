# Android Sunshine host 装配说明（任务56）

本目录实现固定 Sunshine `738edb646494753fed1a4e4155389ae8e6e11fba` 的 Android 平台。源码、补丁与静态检查已交付；NDK 编译、链接、设备授权、真实媒体和输入测试交给 GitHub 云端。此目录不会自动修改主工程或自动下载依赖。

任务78根据run 46259224904的双ABI真实错误补充`0002-stream-rtsp-dependency.patch`：移除桌面`process.h`传递依赖后，`stream.cpp`直接包含固定上游`rtsp.h`，使用原始`launch_session_t`和`launch_session_clear`。固定来源记录覆盖全部12个核心编译单元及相关头，共19份原始文件。构建入口在失败时也归档已生成的CMakeCache、compile_commands、build.ninja与link map；Ninja继续收集其余编译单元的错误，任何失败仍使云端job失败。

## 入口与责任

`src/host.rs::AndroidHostBackend` 实现公共 `HostBackend`。构造参数是本 Engine 的本机 `PlatformToken` 和应用私有 `filesDir/oreach-host` 绝对路径。root Cargo workspace 由构建 owner 加入 `engine/host/android`；Android 工程与最终 engine 依赖由 owner 接入。

调用顺序：

1. 可见 Activity 创建时构造 `ProjectionConsent(activity, callbacks)`；用户操作调用 `request()`。拒绝得到 `permission_denied`，没有 CaptureId 和 ready。
2. `ProjectionService` 先进入 `mediaProjection` 前台服务，再消费授权 Intent、取得 MediaProjection、注册 callback，调用 `onAuthorized(HostCaptureBridge)`。
3. registry 用 `oreach_media_register_capture_v1` 登记 bridge 的 JavaVM/GlobalRef，kind=`OREACH_MEDIA_PLATFORM_ANDROID_CAPTURE`。registration 的 retain/release 由 registry owner 实现；bridge 本身不 DeleteGlobalRef。
4. 将 CaptureId 填入 `HostOptions`，调用 `HostBackend.prepare`。Rust acquire pin 后调用 native prepare；prepare 实际 configure/start 编码器、建立一次 VirtualDisplay，并绑定 GameStream 的三个 TCP 和三个 UDP 端口，才返回 `HostPrepared`。
5. 主机通过认证控制通道登记本次客户端证书，返回主机公开证书。客户端通过双向 TLS 验证服务器，并请求应用列表。
6. 用户停止、系统 onStop、断连、租约撤销进入统一 stop；先使 CaptureId 失效，再后台 interrupt/stop/join，最后释放 pin。pin 引用保证旧回调完成前 Java 对象仍活着。UI 仅在 join 成功后显示 Closed。

`ProjectionService.Callbacks` 必须实现四个方法：

```kotlin
onAuthorized(bridge: HostCaptureBridge)
isSessionAuthorized(bridge: HostCaptureBridge, mediaId: Long, generation: Long): Boolean
onRevoked(bridge: HostCaptureBridge, reason: String)
onFailure(code: String, detail: String)
```

`isSessionAuthorized` 从线程安全的本机已认证会话登记表读取，不依赖网络 DTO、不阻塞主线程；输入每个事件执行前以及 launch/probe 都会核验。`onRevoked` 可在主线程或 stop 线程被调用，必须幂等地失效 CaptureId 并向管理器投递停止，不能同步重入 stop/join。`onFailure` 把错误送回 UI。授权后如不再 prepare，owner 必须后台调用 `bridge.stopAndJoin()`，避免保留录屏前台服务。

## Manifest 片段（由00装配）

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<!-- API33+ 可由页面正常申请通知权限；录屏仍按系统前台服务规则执行。 -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<application>
    <service
        android:name="io.github.chenming0v0.oreach.android.media.host.ProjectionService"
        android:exported="false"
        android:foregroundServiceType="mediaProjection" />
    <service
        android:name="io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService"
        android:label="@string/media_host_accessibility_label"
        android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"
        android:exported="true">
        <intent-filter>
            <action android:name="android.accessibilityservice.AccessibilityService" />
        </intent-filter>
        <meta-data android:name="android.accessibilityservice"
            android:resource="@xml/oreach_remote_accessibility" />
    </service>
</application>
```

无障碍必须由用户在系统设置中手动启用。播放音频需先申请 RECORD_AUDIO；未授权时选择 `audio=muted`。要求 stereo 而真实 AudioRecord 不能启动会使 prepare 返回错误，不能静默宣称系统音频成功。

## Gradle、R8 与库加载（由07装配）

以下路径按仓库根目录解析，已有 Gradle/CMake 顶层不要替换：

```kotlin
android {
    // compileSdk >= 34，云端使用统一锁定版本；minSdk >= 24。
    sourceSets["main"].java.srcDir(rootProject.file("engine/host/android/java"))
    // 构建完成的 arm64-v8a/x86_64 DSO 放进工程已有的 jniLibs staging 目录。
    // sourceSets["main"].jniLibs.srcDir(hostNativeStaging)
}
```

依赖现有 AndroidX activity/lifecycle；instrumentation 使用 AndroidX test runner、JUnit4，真实 UI 驱动由装配 harness 使用 UIAutomator。主 JNI engine 链接 host DSO 时设置 `OREACH_ANDROID_HOST_LIB_DIR`；此 crate 的 build.rs 只链接，不偷偷运行 CMake。

R8 保持 JNI 使用的类与方法名：

```proguard
-keep class io.github.chenming0v0.oreach.android.media.host.HostCaptureBridge { public *; }
-keep class io.github.chenming0v0.oreach.media.host.HostNativeEvents { *; }
```

先 `System.loadLibrary("oreach_android_host")`，再加载引用它的主 JNI 库。native prepare 使用 bridge.eventsType() 从正确 ClassLoader 获取事件类并 RegisterNatives；无额外 `JNI_OnLoad` 或 Java_ 导出。主库不得打包第二份同 SONAME host。host/client 的 ENet/OpenSSL/Boost 等依赖使用各自 static PIC 归档，host 内部默认 hidden、version script 保留10个v1 ABI并独立追加下述私有v2导出、`-Bsymbolic --exclude-libs,ALL`。云端必须检查 DT_NEEDED 与动态导出，避免共享未隔离版本的 crypto/enet。

## 固定 C ABI

所有参数布局、状态码和 DTO 以 `engine/native/include/oreach_media_v1.h`、`engine/media-api` 和 `contracts/media-v1.md` 为准。输出 buffer 由调用方分配，短缓冲返回 -1 并写所需长度。零句柄无效，C++ 异常在边界转换。

| 后缀（前缀 `oreach_media_android_host_`） | 作用与线程 |
| --- | --- |
| `capabilities_v1` | 快速读当前已准备能力；未授权 available=false |
| `create_v1` | 复制事件表，返回登记句柄 |
| `prepare_v1` | `NativeHostPrepare` JSON + capture binding；后台阻塞至真实 listener-ready |
| `snapshot_v1` | `HostPrepared` JSON；未 ready 返回 invalid_state |
| `authorize_certificate_v1` | `NativeHostArm`，将客户端公开证书绑定到当前会话 |
| `cancel_pairing_v1` | `NativeAttemptRequest`；立即撤销本次客户端证书授权 |
| `interrupt_v1` | 立即拒绝新输入、唤醒mail和配对等待 |
| `stop_v1` | 后台join listener/session/task/drain与系统资源，成功才可释放pin |
| `destroy_v1` | 停止后删除句柄；重复使用返回stale_handle |

TLS 校验回调在客户端证书匹配当前会话时发送 verified。输出 offer 的 app_id=null、app_name=`Android Screen`，客户端通过真实 applist 得到 `124658286`。

## JNI 方法与线程

| HostCaptureBridge 实例方法 | descriptor |
| --- | --- |
| `eventsType` | `()Ljava/lang/Class;` |
| `prepare` | `(JJJZZ)Ljava/lang/String;` |
| `isAuthorized` | `()Z` |
| `readVideo` | `(Ljava/nio/ByteBuffer;[J)I` |
| `requestSyncFrame` | `()V` |
| `configureStream` | `(IIII)Ljava/lang/String;` |
| `readAudio` | `(Ljava/nio/ByteBuffer;I)I` |
| `input` | `(JJIDDIJIIID[B)Z` |
| `releaseInput`、`interrupt`、`stopAndJoin` | `()V` |

`HostNativeEvents.signal` 是 static native `(JIILjava/lang/String;)V`。每次原生调用按 JavaVM attach 当前线程，不缓存 JNIEnv。readVideo 使用 4MiB direct buffer、long[3]=PTS微秒/IDR标志/配置revision；readAudio 使用 stereo PCM16 direct buffer，frames为每声道帧数。bytes 在 MediaCodec releaseOutputBuffer 前复制。prepare 与 stopAndJoin 禁止主线程；VirtualDisplay 与手势操作调度到主线程。事件回调只投递，不同步等待管理器。

## 当前能力与用户界面

- 一进程一活动host、一条流；默认跟随被控屏，初始为 30fps/8000kbps。被控屏原始尺寸和 1280×720 兼容尺寸分别探测 30/60/90/120/144fps，按最终成功编码器精确设备声明及源刷新率发布连续包络；H264 Baseline、8bit SDR、BT709 limited（client colorspace=Rec.709、range=limited，即encoderCscMode=2）、Surface encoder。HEVC/AV1/HDR/4:4:4/参考帧失效/多路流不发布。
- 开始前真实枚举、configure/start MediaCodec。输出支持 Annex B、avcC 指定长度封装和独立SPS/PPS，按IDR的PPS/SPS id匹配；不猜未知视频封装。
- 系统播放音频仅API29+，48k stereo，Opus 5/10/20ms；源应用不允许捕获会得到静音。muted使用零PCM协议保活，statistics.audio_source=`none`、audio_frames_captured=0。
- 无障碍提供相对/绝对鼠标→单指触摸、左键tap/drag、滚动、ESC返回、LWIN主页、普通编辑节点文本替换。无障碍后端不支持 raw keyboard、密码字段和原生多点触摸。Shizuku 后端支持原始键盘和多指，按实际后端发布 pen/touch 共享位；笔与手柄仍不支持。
- API32+按协商video与系统capture尺寸去除letterbox，再映射默认显示。API24–31仅允许相同宽高比。API34+等待实际onCapturedContentResize正尺寸且capture/display完全吻合，原点无法确认或部分区域保持仅观看。输入事件带独立mappingRevision，几何更新先完成旧手势抬起再开放新队列。
- 来源尺寸/旋转更新capture几何，用当前协商video尺寸resize同一个VD；不自动改变协议格式。停止后的新连接重新申请consent。首次协商的encoder-only重配保留CaptureId/Projection/VD，并且不会创建第二个VirtualDisplay。
- 触摸抬起回调最长等待5秒；系统未确认收尾则stop返回失败，registry pin继续保留，不能展示Closed。
- `frames_presented` 等客户端字段保持0，不把编码/发送计数冒充呈现。编码器名与实际音频采集计数通过statistics事件提供。

系统API依据：[MediaProjection](https://developer.android.com/media/grow/media-projection)、[MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)、[AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture)、[GestureDescription.StrokeDescription](https://developer.android.com/reference/android/accessibilityservice/GestureDescription.StrokeDescription)。


## 首次协商配置与证据（352）

客户端 `AndroidMediaPort.start` 在首次异步等待前调用公共 `StreamConfigurationOwner.begin`；Coordinator 收到可信 offer 与本机解码模式后，等候进行中的偏好保存完成，取最新的帧率和码率核验并提交。网络预算为2000–500000kbps，默认8000；下次偏好和本次提交相互独立。OperationAccepted只进入Submitted，实际呈现进入StreamingUnconfirmed，v1没有远端参数回执时confirmed为空。v2 会话通过 `live_bitrate` 协商实时码率能力。

`EncoderSelection`共用H264 Surface/Baseline、尺寸/率、对齐、码率范围检查；快速capabilities不创建codec。prepare在媒体管理线程启动默认720p30，唯一创建VD，并以最终成功实例的MediaCodecInfo公布能力。其他帧率为DeviceDeclared，只有实际configure/start成功的当前tuple为ConfigureAccepted，首IDR由已安装实例的读取另外观察。高于30需要API29公开Surface帧率限制和当前源刷新率；不同模式有空洞时包络停止扩展。高帧率吞吐仍需云端真机测量。

现有launch/resume补丁及AndroidApps::execute两次调用prepare_display，只验证并幂等保存待选tuple。RTSP补丁在FEC/音频/包开销归一码率后、session alloc前调用accept_stream；它核对活授权、无活动流、待选tuple、H264/8-bit SDR/BT709 limited/音频，然后调用私有JNI `configureStream(IIII)Ljava/lang/String;`。这份JSON保存config_revision、实际成功的encoder实现、width/height/fps、encoder_bitrate_kbps及configured；没有扩展冻结HostPrepared、MediaStatistics或C ABI。

同模式首次启动调用setParameters更新目标码率，失败直接抛出；模式变化在一个串行owner中暂停输入并等待手势抬起、主线程同VD.detach、join旧drain/清AU/释放旧Surface与codec、创建新的同名codec并configure/start、主线程同VD.resize/setSurface、重查授权、推进revision与几何、请求新IDR。会话内只调码率时，已授权的 `set_bitrate` 命令沿用启动时的 FEC 和音频预算，通过 `setBitrate(Int)` 将 bps 目标交给当前 MediaCodec。编码器接受后返回 `encoder_kbps`。native capture不再次改写码率，long[3]中的revision必须等于RTSP接受值。

系统stop和租约撤销立即失效live；迟到主线程attach在前后核验授权，停止时不会重新附着。部分失败统一revoke，native先join session再bridge.stopAndJoin，最后释放VD/音频/codec/Projection。重配不调用全局interrupt/stopAndJoin来“重启”授权，也不重置consumed/stopped/live。

API29+设置`KEY_MAX_FPS_TO_ENCODER`为float，`KEY_FRAME_RATE`仍是预期PTS/码控提示；保留`KEY_REPEAT_PREVIOUS_FRAME_AFTER`用于静态画面保活。重复画面不是源新帧证据；不设置capture-rate，不伪造PTS。输出format中缺少frame-rate/bitrate时观察值为null。

`capabilityObservation()`为本机云端验收记录提供源刷新率、Projection/VD对象身份、displayId、唯一VD创建计数、bootstrap/current编码器实例、模式声明、配置revision、当前codec输出format可用字段及首IDR时钟。它不发送远端回执。内部configurationObserverForVerification仅用于instrumentation在明确阶段调用真实Projection.stop，不修改授权结果或媒体参数；生产默认null。

新增文件通过现有java/kotlin sourceSets进入APK；私有configureStream是HostCaptureBridge公开方法，由现有`{ public *; }`规则保留。父集成仍须在云端以最终R8 APK解析该签名，并核对arm64-v8a/x86_64、vendor/patch和10个ABI导出。


## 配置云端trace与结果接线（374）

ProjectionService为每次实际授权建立独立ProjectionTrace，仅观察调用，不改变consent/consumed语义。getMediaProjection和createVirtualDisplay调用前及成功返回后分别记录事件、单调时钟和对象身份；debug包同步保存JSONL/logcat。bootstrap、input_paused、重配各阶段、configure返回、Projection.stop/onStop及最终capture_closed沿同一trace记录，记录锁中没有主线程调度或生命周期等待。

私有configureStream返回增加capture_trace_id用于同进程诊断关联；外部v1 DTO和C ABI不变。native accept_stream在同capture接受配置后以OreachStreamTrace记录实际RTSP参数、revision、media_id/generation和prepare_display调用次数。CI要求launch/execute两次幂等prepare，Java采用的编码码率与该真实RTSP记录一致。

唯一readVideo原生消费者仍为video_mediacodec.cpp，分配并读取long[3]；CaptureStreamConfiguration要求三项并填写revision。EncoderBridge.read是同进程内部的PTS/IDR两项生产者，其调用方传入同一个三项数组。既有android_runtime.py→host-abi-smoke路径只加载10项C ABI并测未prepare句柄，不读取视频，保留原样。新instrumentation在真实APK中反射核对configureStream/readVideo/requestSyncFrame类型，正式网络用例再执行JNI；release R8仍由原HostCaptureBridge公开方法keep规则覆盖，云端编译和实际产物验收不能由静态检查代替。

实际接线与精确方法、source/run/APK绑定、三轮增量场景及硬件待验项见tests/media/android-host/README.md的374节。


## 同批准流切换平台实现（397，固定dc900a0合同）

`AndroidHostBackend`在同一个Arc owner实现`HostStreamControl`。`prepare`只校验并登记旧流serial和20秒许可窗口；`drain_and_arm`等待真实旧native session结束、输入reset任务及手势完成、RTSP slot移除，然后调用`armStreamChange`登记同CaptureId的配置许可。完整Stop仍走原interrupt/join，系统/授权watch沿首次HostPrepare的session取消源；交易取消不启动新的全局watch。

`stream_change.cpp`提供独立私有命令导出：

```c
int32_t oreach_android_host_stream_command_v2(uint64_t handle,
    const oreach_media_bytes_v1* request, oreach_media_buffer_v1* output,
    oreach_media_error_v1* error);
```

请求/回复使用设计§6.5的`oreach.host-stream.local`、version=2；initialize幂等读取原始ledger/current serial，arm/drain_arm/abort/finish使用完整key+permit并缓存精确回复，query只读取。短buffer重读不会重做drain。初始化身份在Host.start的既有上下文建立后、listener发布前安装。原10个v1导出及C结构不变。Rust通过同一已加载DSO的可选符号解析，旧包缺符号时`HostStreamControl.supported=false`。

上游`0002-stream-rtsp-dependency.patch`保留原直接rtsp.h依赖并增加以下受控生命周期接缝：

- session.alloc返回前记录同配对client/cert及单调serial；新流只能在Kotlin许可配置接受后分配。
- ENet正常disconnect与显式RTSP owner drain分别标识结束原因；session.stop只允许匹配旧serial、有效窗口及该原因进入预期结束。其他停止、应用取消、cert撤销、编码错误和超时继续完整Stop。
- session.join完成video/audio/control之后，input.reset通过原单线程task_pool排空旧输入队列并等待实际释放；失败立即完整Stop。随后join hook及RTSP erase hook共同产生回收证明。
- RTSP本地drain通过io_context投递，原host控制线程不在stream_mutex中重入RTSP slots锁。空slot也每250ms检查许可截止。
- configuredBitrateKbps在原FEC/音频/协议开销归一前另存原始预算，归一算法保持原样。上游源码和补丁使用固定版本记录追溯。

Kotlin新增公开私有JNI方法：`armStreamChange(String,Long):Boolean`为`(Ljava/lang/String;J)Z`；`configurePreparedStream(String,Int,Int,Int,Int):String`为`(Ljava/lang/String;IIII)Ljava/lang/String;`；`streamObservation():String`为`()Ljava/lang/String;`。已有HostCaptureBridge public keep覆盖三者。

`CaptureStreamConfiguration.configure`仍拒绝第二次普通调用；新configurePrepared只消费精确旧revision的一次性permit。相同mode保留codec，用setParameters更新接受值、清AU、请求新IDR；不同mode保留原pause→detach→join/release→同implementation新codec→同VD resize/attach→重核授权→geometry发布顺序。原Projection、VD和音频采集对象保留。流级releaseInput采用可恢复pauseAndJoin，完整interrupt继续永久release。

`EncoderBridge`的实际输出证据独立于接受值。setParameters清空本次观察；新的INFO_OUTPUT_FORMAT_CHANGED可发布实际尺寸，同mode与旧值相同的fps/bitrate保持null。首IDR按配置代次保存，不因后续丢包IDR请求改写。若设备不给新鲜fps/bitrate，manager必须Pending到期后Failed并完整Stop；平台没有PartialApplied。

客户端408的真实MediaCodec/Stamp/recovery观察算法与JSON保持原样。Rust AndroidSinkFactory实现ClientStreamObservation，在实际create后将预约绑定handle/context，read与close使用同一个owner锁；native destroy和Surface pin释放完成前不能retire。同一library随实际factory保有登记表，不新增第二个native owner。

为保留同Surface的播放音量，NativeBridge新增纯Java StreamAudioBinding接缝；旧AudioOutput停止前记录当前音量，下一sink构造时由同coordinator重新登记SessionAudioOutput并绑定原批准/target，新audioStart在首个PCM提交前恢复音量。观察JSON与JNI现有18签名不变。主线程停止先退休公共owner，旧音频重绑和迟到status不能恢复停止的Surface。PiP在同target交易Pending期间继续核真实lease/offer并保留既有窗口。

平台端AndroidCurrentStreamConfiguration只委托同一个公共controller；初次完整options来自实际startMedia参数，streaming后用严格v2 status绑定可信stream revision。公共controller默认关闭，父集成完成全部生产输入入口和FFI/M1/route/client runtime装配后再启用。coordinator原独立输入队列已接同controller.inputBarrier，token在入队时捕获、发送前复核。

### 限定集成与父运行装配（429）

1. `native/export.map`已在原10项global后追加`oreach_android_host_stream_command_v2;`，host导出检查和release/native_contract独立核对该私有附加符号；冻结v1 header/生成表保持。
2. 父FFI仍须让Host wrapper委托同native AndroidHostBackend的HostStreamControl，runtime和Tailnet使用对应的实际Host owner；实际AndroidSinkFactory以同一Arc交MoonlightClient及ClientStreamObservation，初流创建前也需预约ticket。route/client扩展由父按已合入的公共接口装配。
3. android-client/check_sources.py已增加纯Java参数`StreamAudioBinding`映射，原18项JNI不变；host test_stream_config.py两处断言已迁移到真实许可和启动调用顺序。
4. instrumentation_contract准确登记17类73方法（原15类66项加2类7项）；两类6个S1系统方法单独执行。cloud_pair已接精确选择器、来源清单、真实双端启动和原finally归档，stream_suite二次核验逐方法记录与原始JSONL/tar。原13+3轮保留，默认新增30FPS同批准双切muted/stereo、input_paused系统撤销、awaiting_receipts阶段Stop共4轮。
5. `--stop-phase`可选择其他交易阶段；suite支持重复参数。实际未到达指定阶段即失败。当前manager同步验证后首先公开preparing，validating不会作为可轮询阶段出现。`--revoke-stage`的其他配置阶段与`--stream-fps`须使用设备真实能力，缺硬件保留待验。正例不以accepted、IDR或旧output补足actual/ACK。
6. 共享来源记录登记 stage、0002 补丁和 export.map；其他记录保留。双ABI/R8/JNI、Kotlin/Java/Rust/C++类型及真实媒体仍需同候选的真正云端结果。


## Shizuku 输入后端

被控手机在“我的 → 设置 → 控制这台手机”中准备 Shizuku 13+ 或无障碍；控制其他设备不需要本机输入权限。Shizuku API/provider 固定为 13.1.5。用户在特权管理页选择普通无障碍、Root、Shizuku 或 Dhizuku，并持久保存。Root/Shizuku 使用特权输入，Dhizuku 需策略允许且无障碍已连接；选定来源未就绪时仅观看，不自动切换特权。特权输入失联或注入失败沿现有媒体错误路径停止会话。

`HostInputRouter` 固定会话后端，`ShizukuInputBackend` 执行原有授权与 DisplayInputGeometry 映射，再串行调用 `IHostInputService`。输入 AIDL 仅暴露 owner、探测、配置、输入、释放、固定的本应用无障碍恢复权限授权及销毁；UserService 使用应用 Context 确定调用 UID，绑定 owner 死亡，清除 Binder 调用身份后以 shell/root 注入。会话、generation 和几何 revision 在应用与服务两侧校验，旋转/暂停/退出均先释放旧输入。

JNI `input` 完整参数为 mediaId、generation、kind、x、y、action、pointerId、keyCode、modifiers、flags、pressure、text。触点保留 uint32 ID；flags 位0为 extended、位1为 non-normalized。Sunshine 将修饰位转为按键事件，AndroidKeyState 汇总按住键形成 Android metaState。VK 0x1b/0x5b 继续映射返回/主页。Root/Shizuku 通过独立 submitText 事务提交 UTF-8 文本，使用系统剪贴板与同步粘贴按键；无障碍保留普通节点文本替换。

Android `get_capabilities` 按本次准备能力发布 pen/touch 位；额外 `OREACH_TOUCH_CURSOR_FEATURE=0x10000000` 表示触摸模拟主机需要客户端本地光标，不触发 Windows 的光标切换消息。公共 JSON 字段和账号接口沿用现有合同。

Provider 使用跨用户权限保护，UserService 使用稳定 tag/version、daemon(false)，release R8 保留服务构造器、AIDL 与完整 JNI 入口。许可见 `LICENSE.shizuku-api`；真机验收及本轮验证记录见 `privileges.md`。


## 0.5 Beta 2：特权采集与后台所有者

`ProjectionService` 同时接收系统录屏票据和已选 Root/Shizuku 的特权票据。前者保持一次性 MediaProjection 生命周期；后者使用 specialUse 前台类型、`PrivilegedCapture` / `CaptureUserService` 跨进程 Surface 镜像，二者共享现有 HostCaptureBridge、编码器和账号认证链路。特权采集停止先关闭镜像和音频，再销毁同进程输入服务；旧请求不能重启已关闭的采集源。

`PrivilegedCaptureController` 跟随 Application 的 MediaCoordinator 观察已认证连接。普通无障碍/Dhizuku 的录屏对话框仍由可见 Activity 的 AndroidCaptureControls 发起。Application 的唯一运行时由 SessionRuntimeOwner 管理；后台开关开启后由 SessionService 保留，不重复创建账号轮询器。

默认显示已由特权镜像确认时立即发布完整采集几何，SurfaceControl 使用居中等比投影。音频实际启动探测在 native prepare 之前完成，并与会话启动使用同一互斥锁，避免声明 stereo 后才降级。更完整的权限、限制与使用入口见 [privileges.md](privileges.md)。
