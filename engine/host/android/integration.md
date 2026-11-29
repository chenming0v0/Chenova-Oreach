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
6. 用户停止、系统 onStop、旋转、断连、租约撤销进入统一 stop；先使 CaptureId 失效，再后台 interrupt/stop/join，最后释放 pin。pin 引用保证旧回调完成前 Java 对象仍活着。UI 仅在 join 成功后显示 Closed。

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
| `setBitrate` | `(I)V` |
| `readAudio` | `(Ljava/nio/ByteBuffer;I)I` |
| `input` | `(JJIDDI[B)Z` |
| `releaseInput`、`interrupt`、`stopAndJoin` | `()V` |

`HostNativeEvents.signal` 是 static native `(JIILjava/lang/String;)V`。每次原生调用按 JavaVM attach 当前线程，不缓存 JNIEnv。readVideo 使用 4MiB direct buffer、long[2]=PTS微秒/IDR标志；readAudio 使用 stereo PCM16 direct buffer，frames为每声道帧数。bytes 在 MediaCodec releaseOutputBuffer 前复制。prepare 与 stopAndJoin 禁止主线程；VirtualDisplay 与手势操作调度到主线程。事件回调只投递，不同步等待管理器。

## 当前能力与用户界面

- 一进程一活动host、一条流；1280×720/30、H264 Baseline、8bit SDR、BT709 limited（client colorspace=Rec.709、range=limited，即encoderCscMode=2）、Surface encoder。HEVC/AV1/HDR/4:4:4/参考帧失效/多路流不发布。
- 开始前真实枚举、configure/start MediaCodec。输出支持 Annex B、avcC 指定长度封装和独立SPS/PPS，按IDR的PPS/SPS id匹配；不猜未知视频封装。
- 系统播放音频仅API29+，48k stereo，Opus 5/10/20ms；源应用不允许捕获会得到静音。muted使用零PCM协议保活，statistics.audio_source=`none`、audio_frames_captured=0。
- 无障碍提供相对/绝对鼠标→单指触摸、左键tap/drag、滚动、ESC返回、LWIN主页、普通编辑节点文本替换。raw keyboard、密码字段、手柄、笔、原生多点触摸不支持；上游pen/touch共享位保持0。
- API32–33全屏捕获去除letterbox后映射到物理显示。API24–31只在显示与720p同宽高比时发布输入。API34+虽然请求default-display授权，但公开API无法证明系统没有覆盖为单应用共享，本轮所有输入能力为false。UI显示“当前共享模式仅支持观看，无法确认全屏输入坐标”。
- 尺寸/旋转变化停止当前会话并提示 `media_host_consent_required`，重新经可见Activity授权；不重用旧Intent、不创建第二个VirtualDisplay。
- 触摸抬起回调最长等待5秒；系统未确认收尾则stop返回失败，registry pin继续保留，不能展示Closed。
- `frames_presented` 等客户端字段保持0，不把编码/发送计数冒充呈现。编码器名与实际音频采集计数通过statistics事件提供。

系统API依据：[MediaProjection](https://developer.android.com/media/grow/media-projection)、[MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)、[AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture)、[GestureDescription.StrokeDescription](https://developer.android.com/reference/android/accessibilityservice/GestureDescription.StrokeDescription)。
