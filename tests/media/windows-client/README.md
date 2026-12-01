# Windows 媒体客户端接线与云端验证

任务226将视频实现替换为固定 Moonlight Qt 的原始 FFmpeg、pacer、D3D11VA/DXVA2/SDL renderer；保留 H.264 SDR 8bit 能力、Opus multistream 播放、窗口输入、Rust sink factory 与 AWT/Compose 托管模块。所有下列编译、应用与媒体执行只允许主代理在 GitHub 云端安排。本次只做源码编辑和静态验证。

## 原生 C ABI

`oreach_windows_media.dll` 实现冻结的三个入口：

- `oreach_media_windows_sinks_capabilities_v1`：返回 `RoleCapabilities` JSON。在独占bridge/SDL环境使用正式AUTO decoder、renderer和Pacer逐档配置720p30/60/90/120/144，确认真实pull等待及完整回收后发布连续前缀；初始化仍使用固定720p60样本。长度查询与重试复用5秒快照，输出变化使快照失效，活跃流只读缓存。
- `oreach_media_windows_sinks_create_v1(binding, context, events, ...)`：只接受本进程 HWND binding，返回单调 owner 号与按值回调表。video capabilities=0，audio capabilities=`ARBITRARY_DURATION`。同进程最多一个 owner。
- `oreach_media_windows_sinks_destroy_v1`：要求 video/audio cleanup 已完成；活跃返回 busy，重复销毁返回 stale_handle。SDL foreign window 包装不销毁壳 HWND。

本机辅助头 `engine/client/windows/native/windows_control.h` 增加两个私有入口，不改公共头：

- `oreach_windows_sinks_options_v1(owner, hardware, muted, native_input, input_callback, userdata, error)`：create 后、setup 前设置。hardware=0 为默认软件；hardware=1 使用上游 AUTO 选择，按 D3D11VA、DXVA2、软件回退。native_input=1 时 callback 接收冻结 `InputBatchRequest` JSON，装配必须转给 `ClientBackend::input`，保持 lease/generation 验证。Compose 模式为0，避免和 AWT 双发。
- `oreach_windows_sinks_readback_v1(owner, utf8_absolute_path, error)`：排入下一次真实呈现读回。SDL从当前 backbuffer 读回，D3D从 swapchain backbuffer 复制 staging texture。文件在对应 present 前保存，呈现成立仍以 FRAME_PRESENTED 为准；若没有后续帧，关闭会取消待读回请求。

所有跨 DLL 数据由调用方分配，无 STL 对象、异常或分配器责任跨 ABI。视频 submit 复制完整 AU 并等待 Moonlight pull 解码器的 LiCompleteVideoFrame；其 DR_NEED_IDR 原样转换返回，异步请求走 IDR_REQUESTED。解码输出经 opaque_ref 保留完整 frame_index/PTS，pacer 排队与丢帧由上游管理。停止先唤醒并 join 上游线程，随后完成待处理输入。只有 SDL_RenderPresent 正常完成且窗口可见或 D3D Present==S_OK 才上报 FRAME_PRESENTED；occluded 不上报。能力来源 `moonlight-ffmpeg-h264-auto-config-v2` 发布有限连续配置包络，旧sample-v1仅允许默认30；正式启动仍重新initialize。

Opus保留协商采样率、1–8声道、streams、coupled_streams与mapping。PCM缓冲50ms、压缩包队列12包，设备回调实际消费才增长 AUDIO_PLAYED，静音不打开音频设备。正式能力公布 H.264/8-bit/SDR、muted/stereo；hardware依据AUTO实际选择记录，5.1/7.1仍需各自验收。配置接受不声明持续吞吐。

## Rust 与任务51接线

构建 owner 将 `client/windows` 加入 engine workspace；不得通过嵌套 `[workspace]` 规避。crate 名 `oreach-windows-media`。

```rust
let media = unsafe { WindowsMediaLibrary::load(&native_dir.join("oreach_windows_media.dll"))? };
let registry = unsafe { SurfaceRegistry::load(&native_dir.join("oreach_engine.dll"), platform_token)? };
let factory = WindowsSinkFactory {
    library: media,
    registry,
    options: WindowsSinkOptions::default(),
    input: None, // AWT 模式经 Engine.request("media.input", ...) 送入任务51
};
// Arc::new(factory) 注入 MoonlightClient::new 的 NativeSinkFactory。
```

`create(surface, context, options, events)` 已适配任务51最新签名，muted 从 `StreamOptions.audio` 读取。registry acquire → sinks_create → options；NativeSinkOwner.close 在 client stop 后执行 sinks_destroy → release pin。close 失败保留 owner/pin 重试。Drop 不能提前释放活跃回调；误用 Drop 时保留原生对象和模块，管理器必须显式 close。

`WindowsVideoSink(Arc<WindowsSinks>)`、`WindowsAudioSink(Arc<WindowsSinks>)` 实现公共 Rust traits，可供不经任务51表透传的装配使用。两种消费方式不能同时驱动同一 sink。高频 AU 不经过 JSON/UniFFI。

## Kotlin 托管

源目录 `desktopApp/.../desktop/media/client/` 独立于 Main/共享 UI：

1. `DesktopMediaRegistry(engineLibrary, platformToken)` 用 JNA 调冻结 Engine registry。必须加载本进程同一绝对路径 DLL；Canvas 实现 peer 后在 EDT 注册真实 HWND，返回 SurfaceId。
2. `DesktopMediaLifecycle` 注入 `stopAndAwaitClosed`、onSurfaceReady、onFailure。停止必须等待 client callbacks/threads/pin 回收。视图移除、父窗口销毁、HWND重建前先 `await close()`；失败保留原窗口，调用 `retryClose()`。窗口销毁不能仅等待 media.stop accepted。
3. `DesktopMediaView` 在 SwingPanel 中托管 Canvas。`inputFactory` 根据预分配的 media_id/generation 与协商视频几何构造 `DesktopInputMapper`。ID 用 ULong，JSON按整数原文写入，不经 Double。
4. mapper 的 send 回调调用 `Engine.request("media.input", json)` 并验证 accepted_count。键盘携带虚拟键/左右与扩展标志/modifiers；绝对坐标去 letterbox，相对鼠标焦点内到边缘回中，滚轮一格120。默认原始键模式不发送 keyTyped；显式文本模式通过 IME committed 或字符转 UTF8，并支持编辑键。失焦/拥塞/stop 发 release_all。
5. `DesktopMediaFullscreen` 在已有 Window HWND 上修改样式与几何，避免 dispose/setUndecorated 重建 Surface；resize/DPI由每帧重新读取输出尺寸与视频矩形处理。

AWT输入与原生 SDL 输入二选一。`native_input=true` 的回调需要是快速有界入队，不允许回调重入 stop/destroy。

## 云端依赖与独立入口

精确清单：`dependencies.json`。UCRT64 FFmpeg avcodec/avutil/swscale、SDL2、Opus需安装到主代理构建的同一 prefix，含 pkg-config `.pc`；无需 Qt。构建只读46固定锁。D3D11/DXGI/D3D9/DXVA2/DWM/User32/GDI32/Ole32 使用云端 Windows SDK 或对应 MinGW 头/库。需要支持 ID3D11Device5、ID3D11DeviceContext4、IDXGISwapChain4 的头文件；compat 补齐 MinGW AV1 GUID 名称。上游 h264bitstream 源码已纳入构建。五个原始 shader 在构建时嵌入 DLL，无需 fxc 或额外资源复制。

以下命令仅在真正 GitHub Windows runner：

```bash
python -B tests/media/windows-client/run_cloud.py \
  --build build/windows-client --prefix C:/cloud/media-prefix \
  --runtime-bin C:/msys64/ucrt64/bin --ffmpeg C:/cloud/media-prefix/bin/ffmpeg.exe
```

默认软件/静音适用于 windows-2022 子回归，真实可播放音频的交互 runner 加 `--audio`；硬件独立实验加 `--hardware`。脚本拒绝 hei1491、本机及非 GitHub 环境；构建 `renderer_smoke`、`input_roundtrip`、`abi_loader`、`mode_probe_validation`，递归检查 PE imports，复制运行依赖到 `中文 空格媒体验证/` 后隔离原 PATH运行。FFmpeg CLI生成30秒720p30、GOP=60、无 B 帧的测试码流，parser 提取真实关键帧标志，断言同时包含 IDR/P 帧；两轮真实窗口呈现/读回、resize、首帧≤10秒、≥60个已呈现帧、音频消费/静音与正常回收均断言。合成码流子回归不当作 Sunshine capture 验收。

独立 CMake 也可由07统一父目标消费：

```bash
cmake -S engine/client/windows -B build/windows-sinks -G Ninja \
  -DCMAKE_PREFIX_PATH=C:/cloud/media-prefix -DOREACH_WINDOWS_MEDIA_TESTS=ON -DCMAKE_BUILD_TYPE=Release
cmake --build build/windows-sinks
```

Kotlin 模块可独立类型编译，不依赖未接线的主 UI：

```bash
./gradlew -p tests/media/windows-client/kotlin compileKotlin
```

构建 owner 登记 workspace 后，在 MSVC Rust job 真正加载 UCRT64 DLL：

```bash
OREACH_WINDOWS_MEDIA_LIBRARY=C:/cloud/package/native/oreach_windows_media.dll \
  cargo test --manifest-path engine/Cargo.toml -p oreach-windows-media --test native_loading
```

另可用 MSVC `cl /std:c11 /utf-8 tests/media/windows-client/abi_loader.c /Iengine/native/include /Fe:abi_loader_msvc.exe` 编译 C loader，绝对路径加载相同 DLL。不要把 UCRT64 `.a` 作为 MSVC `.lib`链接，Rust使用动态符号。

## 真实原生链路和输入

`run_live_cloud.py` 复用任务51的配对/证书 harness，注入本任务真实 video/audio sink。需要云端交互桌面≥2560×1440、主屏真实可捕获、系统音频设备、随包 Sunshine、已构建 protocol/windows sink、Tesseract CLI，测试窗口与客户端窗口不能互相遮住。录制验证应用必须保持客户端在同一捕获主屏。该独立模式为 loopback 原生功能验证；53正式QUIC/Tailnet由主代理用相同 sink/输入窗口接入。

```bash
python -B tests/media/windows-client/run_live_cloud.py \
  --protocol C:/cloud/package/native/oreach_media_client.dll \
  --sinks C:/cloud/package/native/oreach_windows_media.dll \
  --sunshine C:/cloud/package/media/sunshine/sunshine.exe \
  --input-window C:/cloud/build/input_roundtrip.exe \
  --tesseract C:/cloud/tools/tesseract.exe --tessdata C:/cloud/tools/tessdata --output build/windows-live-evidence
```

脚本执行两轮真实配对、applist、launch、每轮至少30秒播放、至少60个真实呈现、10秒内首帧、真实输入点击与随机字符串、呈现目标 OCR 识别 nonce/text、按住 Shift 后断开释放、第二次连接及窗口/进程回收。`input_roundtrip`只从 Win32 OS 消息更新 button/text与按下集合；无直接注入结果接口。

完整 live 按正式装配实际调用 `options(hardware=1, muted=0, native_input=0)`，即 Moonlight `VDS_AUTO`，随后按 media_id/generation 设置初始音量0。首帧后显式恢复100音量，再验证 WASAPI实际播放。原生 smoke/reorder 的 forced-software 基线独立保留。

`live-auto-1.jsonl`、`live-auto-2.jsonl` 保存真实options/volume调用参数和返回值、每轮context/session/PID/client与sink句柄/HWND，以及sink回调5/6/7/8/9/11的原始数据。回调复制、序号与 `observed_monotonic_ns` 在同一锁下生成，index/PTS保留64位整数；`monotonic_us` 原样保存，decoded/statistics的原生值可为0，不能当作独立解码耗时。两轮沿既有协议夹具使用相同media_id=9/wire_id=7/generation=2，使用不同create句柄及轮次身份区分生命周期。

`live-evidence.json` 关联两轮trace、截图、锁/源码/实际二进制hash及source/run/attempt。最后事件8必须位于client.close期间、全部视频回调之后；终态decoded/presented必须等于原始事件计数，并核对received=presented+dropped。音频终态仅要求实际SDL消费，不假定视频最终统计与并发音频最后通知完全同步。随后还须验证sink destroy成功、HWND线程退出、窗口消失以及100ms内无迟到回调；外层验证Sunshine及输入进程退出。

实际decoder名称来自生产MoonlightBridge成功提交包时读取的AVCodecContext.codec/hw_device_ctx，按同轮事件8关联原始帧。普通hosted预期记录 `moonlight-h264-software` 软件回退；若实际出现hardware后缀则如实保存，仍标记 `gpu_validation=not-established`，名称不含adapter身份，不能据此验收硬解性能或120FPS。若decode事件与最终统计不符，保留原始trace并失败，不放宽门槛。

公开live产物仅为 `live-evidence.json`、两份 `live-auto-*.jsonl`、两份 `live-*.bmp`、`desktop-layout.json`、`host-observation.json`。`cloud_interactive` 显式复制此白名单并校验公开副本；`private-host/` 含测试身份，不能公开归档。完整live开始前显式执行 `python -B tests/media/windows-client/test_live_auto.py`；该入口仅使用Python文件/内存和mock DLL/窗口，覆盖实际options调用、回调路径及旧software/错轮/重复帧/伪decoder/缺终态/hash篡改等反例。

主代理正式路由验收将证据整理成 `verify_evidence.py --roundtrip evidence.json` 要求的字段（脚本直接列出所有必填项），含30秒、首帧、真实播放/采集、nonce、OS输入、回传画面、第二连接与清理证据。源SHA/lock hash和所有截图/日志hash必须记录。此入口校验文件和证据，不自行构造认证路由或替换主代理的端到端编排。

## Moonlight 配置验证与正式云端接线

`windows-native` producer将 `mode_probe_validation.exe` 纳入必需暂存、PE依赖检查和完整ZIP。`cloud_checks.py` 核producer的source/run/attempt/lock与native文件hash，运行生产DLL的abi_loader并要求 `--require-config --require-software`，再运行独立配置生命周期场景。两种证明都必须通过，随后继续既有renderer/reorder/恢复门槛。

成功和失败的 `mode-probe.json` / `mode-probe.log` 均进入现有hosted产物；180秒超时明确失败，C++即时刷新诊断。完整命令与证据字段见 [mode_probe/README.md](mode_probe/README.md)。平台JUnit门禁保留原21项并追加5项配置测试，配置类共26项、完整desktop80项；缺失或跳过必需用例会失败。

## 本机静态校验

```bash
python -B tests/media/windows-client/check_static.py
# 可用 --dependency-path 指向已有 Python tree-sitter wheel 解包目录。
```

检查冻结哈希、ABI符号、自有文件LF/BOM/尾空白、Python AST、JSON/TOML，以及全部 vendor hash、真实构建入口、compat 签名/唤醒/join、解码与呈现统计接点和 shader 清单；vendor 原字节不做格式整理。可选检查C/C++/Rust/Kotlin语法。Kotlin tree-sitter 对长类的普通调用有解析歧义，脚本明确记录并逐个出错成员独立复核；不能代替云端 Kotlin/C++/Rust 编译。运行时截图、帧率、音频和输入结果由云端产物填写，本次没有实际媒体执行证据。


## 任务226云端接入要求

1. 主代理 cherry-pick Windows 分支提交后，使用现有 media-control2 的原生 prefix 构建；工作流路径过滤需覆盖 `engine/client/windows/**`、`tests/media/windows-client/**`。本任务不修改工作流、不推送。
2. 云端先执行 `python -B tests/media/windows-client/check_static.py`。若提供固定归档，再执行 `check_moonlight.py --archive <moonlight-qt.tar.gz>`。PE import 暂存器会拒绝 Qt5/Qt6 DLL 依赖。通用 `engine/ci/check_static.py` 当前对 engine 下全部文件做 UTF-8/LF 断言；主代理需先为 vendor 原字节及二进制 shader 分流到 hash 校验，再将它用于本提交。
3. 运行软件/静音与有音频的 smoke；有真实 GPU 的 runner 单独验证 `--hardware`，日志需确认实际选中的 D3D11VA 或 DXVA2。硬件请求回退软件不能算硬解通过。
4. 使用现有 Sunshine live harness 验证帧数大于零、连续 P 帧、无恢复风暴、窗口 resize、target OCR、音频消费、输入释放、停止期间 pending submit 回收和二次连接。再以 144/165/240 fps 协商验证没有旧 120 fps 限制；实际呈现率由云端机器与显示器决定。
5. 将 `vendor/`、`sources.json`、`SOURCES.md` 和三份上游许可加入源码/SBOM。FFmpeg、SDL2、Opus继续使用项目固定依赖，不加入 Qt/SDL_ttf 或第二份网络 common-c。

本地静态检查不能确认 UCRT64/MSVC 编译和真实设备结果；这些检查由主代理 Actions 产物给出。
