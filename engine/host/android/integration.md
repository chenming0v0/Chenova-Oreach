# Android Sunshine host 装配说明（任务56）

本目录实现固定 Sunshine `738edb646494753fed1a4e4155389ae8e6e11fba` 的 Android 平台。源码、补丁与静态检查已交付；NDK 编译、链接、设备授权、真实媒体和输入测试交给 GitHub 云端。此目录不会自动修改主工程或自动下载依赖。

任务78根据run 46259224904的双ABI真实错误补充`0002-stream-rtsp-dependency.patch`：移除桌面`process.h`传递依赖后，`stream.cpp`直接包含固定上游`rtsp.h`，使用原始`launch_session_t`和`launch_session_clear`。`upstream-hashes.json`锁定全部12个核心编译单元及相关头，共19份原始文件。构建入口在失败时也归档已生成的CMakeCache、compile_commands、build.ninja与link map；Ninja继续收集其余编译单元的错误，任何失败仍使云端job失败。

## 入口与责任

`src/host.rs::AndroidHostBackend` 实现公共 `HostBackend`。构造参数是本 Engine 的本机 `PlatformToken` 和应用私有 `filesDir/oreach-host` 绝对路径。root Cargo workspace 由构建 owner 加入 `engine/host/android`；Android 工程与最终 engine 依赖由 owner 接入。

调用顺序：

1. 可见 Activity 创建时构造 `ProjectionConsent(activity, callbacks)`；用户操作调用 `request()`。拒绝得到 `permission_denied`，没有 CaptureId 和 ready。
2. `ProjectionService` 先进入 `mediaProjection` 前台服务，再消费授权 Intent、取得 MediaProjection、注册 callback，调用 `onAuthorized(HostCaptureBridge)`。
3. registry 用 `oreach_media_register_capture_v1` 登记 bridge 的 JavaVM/GlobalRef，kind=`OREACH_MEDIA_PLATFORM_ANDROID_CAPTURE`。registration 的 retain/release 由 registry owner 实现；bridge 本身不 DeleteGlobalRef。
4. 将 CaptureId 填入 `HostOptions`，调用 `HostBackend.prepare`。Rust acquire pin 后调用 native prepare；prepare 实际 configure/start 编码器、建立一次 VirtualDisplay，并绑定 GameStream 的三个 TCP 和三个 UDP 端口，才返回 `HostPrepared`。
5. 01 配对先 `arm_pairing`，待返回 armed 才允许 client 发 getservercert；随后提交同 attempt/PIN。pending 关联来自固定上游 `get_pending_pairings()`，保留密码验证结果事件。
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

先 `System.loadLibrary("oreach_android_host")`，再加载引用它的主 JNI 库。native prepare 使用 bridge.eventsType() 从正确 ClassLoader 获取事件类并 RegisterNatives；无额外 `JNI_OnLoad` 或 Java_ 导出。主库不得打包第二份同 SONAME host。host/client 的 ENet/OpenSSL/Boost 等依赖使用各自 static PIC 归档，host 内部默认 hidden、version script 限定10个ABI、`-Bsymbolic --exclude-libs,ALL`。云端必须检查 DT_NEEDED 与动态导出，避免共享未隔离版本的 crypto/enet。

## 固定 C ABI

所有参数布局、状态码和 DTO 以 `engine/native/include/oreach_media_v1.h`、`engine/media-api` 和 `contracts/media-v1.md` 为准。输出 buffer 由调用方分配，短缓冲返回 -1 并写所需长度。零句柄无效，C++ 异常在边界转换。

| 后缀（前缀 `oreach_media_android_host_`） | 作用与线程 |
| --- | --- |
| `capabilities_v1` | 快速读当前已准备能力；未授权 available=false |
| `create_v1` | 复制事件表，返回登记句柄 |
| `prepare_v1` | `NativeHostPrepare` JSON + capture binding；后台阻塞至真实 listener-ready |
| `snapshot_v1` | `HostPrepared` JSON；未 ready 返回 invalid_state |
| `arm_pairing_v1` | `NativeHostArm`，登记attempt后立即返回；watcher等待pending |
| `submit_pairing_pin_v1` | `PairingPin`，后台等待上游密码握手；不能在HTTP线程调用 |
| `cancel_pairing_v1` | `NativeAttemptRequest`；不取prepare/PIN串行锁，可立即打断 |
| `interrupt_v1` | 立即拒绝新输入、唤醒mail和配对等待 |
| `stop_v1` | 后台join listener/session/task/drain与系统资源，成功才可释放pin |
| `destroy_v1` | 停止后删除句柄；重复使用返回stale_handle |

配对事件只在真实 `nvhttp::pin` 返回后发 verified；提交事件不能当作握手完成。输出 offer 的 app_id=null、app_name=`Android Screen`，客户端通过真实 applist 得到 `124658286`。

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
| `input` | `(JJIDDI[B)Z` |
| `releaseInput`、`interrupt`、`stopAndJoin` | `()V` |

`HostNativeEvents.signal` 是 static native `(JIILjava/lang/String;)V`。每次原生调用按 JavaVM attach 当前线程，不缓存 JNIEnv。readVideo 使用 4MiB direct buffer、long[3]=PTS微秒/IDR标志/配置revision；readAudio 使用 stereo PCM16 direct buffer，frames为每声道帧数。bytes 在 MediaCodec releaseOutputBuffer 前复制。prepare 与 stopAndJoin 禁止主线程；VirtualDisplay 与手势操作调度到主线程。事件回调只投递，不同步等待管理器。

## 当前能力与用户界面

- 一进程一活动host、一条流；默认1280×720/30/8000kbps，有限候选为同分辨率30/60/90/120/144，按最终成功编码器精确设备声明及源刷新率发布连续包络；H264 Baseline、8bit SDR、BT709 limited（client colorspace=Rec.709、range=limited，即encoderCscMode=2）、Surface encoder。HEVC/AV1/HDR/4:4:4/参考帧失效/多路流不发布。
- 开始前真实枚举、configure/start MediaCodec。输出支持 Annex B、avcC 指定长度封装和独立SPS/PPS，按IDR的PPS/SPS id匹配；不猜未知视频封装。
- 系统播放音频仅API29+，48k stereo，Opus 5/10/20ms；源应用不允许捕获会得到静音。muted使用零PCM协议保活，statistics.audio_source=`none`、audio_frames_captured=0。
- 无障碍提供相对/绝对鼠标→单指触摸、左键tap/drag、滚动、ESC返回、LWIN主页、普通编辑节点文本替换。raw keyboard、密码字段、手柄、笔、原生多点触摸不支持；上游pen/touch共享位保持0。
- API32+按协商video与系统capture尺寸去除letterbox，再映射默认显示。API24–31仅允许相同宽高比。API34+等待实际onCapturedContentResize正尺寸且capture/display完全吻合，原点无法确认或部分区域保持仅观看。输入事件带独立mappingRevision，几何更新先完成旧手势抬起再开放新队列。
- 来源尺寸/旋转更新capture几何，用当前协商video尺寸resize同一个VD；不自动改变协议格式。停止后的新连接重新申请consent。首次协商的encoder-only重配保留CaptureId/Projection/VD，并且不会创建第二个VirtualDisplay。
- 触摸抬起回调最长等待5秒；系统未确认收尾则stop返回失败，registry pin继续保留，不能展示Closed。
- `frames_presented` 等客户端字段保持0，不把编码/发送计数冒充呈现。编码器名与实际音频采集计数通过statistics事件提供。

系统API依据：[MediaProjection](https://developer.android.com/media/grow/media-projection)、[MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)、[AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture)、[GestureDescription.StrokeDescription](https://developer.android.com/reference/android/accessibilityservice/GestureDescription.StrokeDescription)。


## 首次协商配置与证据（352）

客户端 `AndroidMediaPort.start` 在首次异步等待前调用公共 `StreamConfigurationOwner.begin`；Coordinator 在可信offer和上游默认decoder精确模式交集通过后，使用公共policy序列化冻结偏好。网络预算为2000–20000kbps，默认8000；下次偏好和本次提交相互独立。OperationAccepted只进入Submitted，实际呈现进入StreamingUnconfirmed，v1没有远端参数回执时confirmed为空。`changeCurrent`返回Unsupported，保留当前Surface及会话。

`EncoderSelection`共用H264 Surface/Baseline、尺寸/率、对齐、码率范围检查；快速capabilities不创建codec。prepare在媒体管理线程启动默认720p30，唯一创建VD，并以最终成功实例的MediaCodecInfo公布能力。其他帧率为DeviceDeclared，只有实际configure/start成功的当前tuple为ConfigureAccepted，首IDR由已安装实例的读取另外观察。高于30需要API29公开Surface帧率限制和当前源刷新率；不同模式有空洞时包络停止扩展。高帧率吞吐仍需云端真机测量。

现有launch/resume补丁及AndroidApps::execute两次调用prepare_display，只验证并幂等保存待选tuple。RTSP补丁在FEC/音频/包开销归一码率后、session alloc前调用accept_stream；它核对活授权、无活动流、待选tuple、H264/8-bit SDR/BT709 limited/音频，然后调用私有JNI `configureStream(IIII)Ljava/lang/String;`。这份JSON保存config_revision、实际成功的encoder实现、width/height/fps、encoder_bitrate_kbps及configured；没有扩展冻结HostPrepared、MediaStatistics或C ABI。

同模式首次启动调用setParameters更新目标码率，失败直接抛出；模式变化在一个串行owner中暂停输入并等待手势抬起、主线程同VD.detach、join旧drain/清AU/释放旧Surface与codec、创建新的同名codec并configure/start、主线程同VD.resize/setSurface、重查授权、推进revision与几何、请求新IDR。`setBitrate(Int)`保留为本机方法（bps），无静默clamp，也不构成远端修改接口。native capture不再次改写码率，long[3]中的revision必须等于RTSP接受值。

系统stop和租约撤销立即失效live；迟到主线程attach在前后核验授权，停止时不会重新附着。部分失败统一revoke，native先join session再bridge.stopAndJoin，最后释放VD/音频/codec/Projection。重配不调用全局interrupt/stopAndJoin来“重启”授权，也不重置consumed/stopped/live。

API29+设置`KEY_MAX_FPS_TO_ENCODER`为float，`KEY_FRAME_RATE`仍是预期PTS/码控提示；保留`KEY_REPEAT_PREVIOUS_FRAME_AFTER`用于静态画面保活。重复画面不是源新帧证据；不设置capture-rate，不伪造PTS。输出format中缺少frame-rate/bitrate时观察值为null。

`capabilityObservation()`为本机云端验收记录提供源刷新率、Projection/VD对象身份、displayId、唯一VD创建计数、bootstrap/current编码器实例、模式声明、配置revision、当前codec输出format可用字段及首IDR时钟。它不发送远端回执。内部configurationObserverForVerification仅用于instrumentation在明确阶段调用真实Projection.stop，不修改授权结果或媒体参数；生产默认null。

新增文件通过现有java/kotlin sourceSets进入APK；私有configureStream是HostCaptureBridge公开方法，由现有`{ public *; }`规则保留。父集成仍须在云端以最终R8 APK解析该签名，并核对arm64-v8a/x86_64、vendor/patch/hash和10个ABI导出。


## 配置云端trace与结果接线（374）

ProjectionService为每次实际授权建立独立ProjectionTrace，仅观察调用，不改变consent/consumed语义。getMediaProjection和createVirtualDisplay调用前及成功返回后分别记录事件、单调时钟和对象身份；debug包同步保存JSONL/logcat。bootstrap、input_paused、重配各阶段、configure返回、Projection.stop/onStop及最终capture_closed沿同一trace记录，记录锁中没有主线程调度或生命周期等待。

私有configureStream返回增加capture_trace_id用于同进程诊断关联；外部v1 DTO和C ABI不变。native accept_stream在同capture接受配置后以OreachStreamTrace记录实际RTSP参数、revision、media_id/generation和prepare_display调用次数。CI要求launch/execute两次幂等prepare，Java采用的编码码率与该真实RTSP记录一致。

唯一readVideo原生消费者仍为video_mediacodec.cpp，分配并读取long[3]；CaptureStreamConfiguration要求三项并填写revision。EncoderBridge.read是同进程内部的PTS/IDR两项生产者，其调用方传入同一个三项数组。既有android_runtime.py→host-abi-smoke路径只加载10项C ABI并测未prepare句柄，不读取视频，保留原样。新instrumentation在真实APK中反射核对configureStream/readVideo/requestSyncFrame类型，正式网络用例再执行JNI；release R8仍由原HostCaptureBridge公开方法keep规则覆盖，云端编译和实际产物验收不能由静态检查代替。

实际接线与精确方法、source/run/APK绑定、三轮增量场景及硬件待验项见tests/media/android-host/README.md的374节。
