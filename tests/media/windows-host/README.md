# Windows host 局部云端验收

这些入口只在云端运行编译和 OS 测试。静态 `check_static.py` 可本机执行，不编译。工作根为 `Chenova-Oreach`。需要 Windows 10 1903+ x64 普通交互用户、物理显示或已安装签名 IDD、Rust 1.100.1、CMake 3.25+、MSVC；Sunshine 独立使用 UCRT64 和上游锁定依赖。没有活动输出直接 `capture_unavailable`，不得以合成画面或跳过测试算通过。

## 自动编码器选择合同

正式 host 省略 `encoder` 配置，使用固定 Sunshine `738edb646494753fed1a4e4155389ae8e6e11fba` 的默认选择：Windows 按 NVENC、QuickSync、AMDVCE、MediaFoundation、software 顺序探测。软件回退继续使用 ultrafast/zerolatency。能力协商维持 H.264、1280×720、30 FPS、8-bit SDR。

该版本 `src/video.cpp:3794–3822/3865–3876` 在真实 probe 通过、设置 `chosen_encoder` 和每 codec 后端后输出 `Found H.264 encoder: <codec> [<backend>]`。此事件证明本次 probe 最终选中；`Trying encoder`、`Creating encoder`、GPU 名称和其他 codec 的 Found 不能替代它。上游 `src/config.cpp:779` 的 encoder 默认值为空，不能写未定义的 `encoder = auto`。

`HostPrepared.offer.codecs[].implementation` 保留本次子进程 stdout 中最终选中的完整名称；只有下列已核实组合发布 `hardware=true`：

| implementation | 固定上游依据 |
| --- | --- |
| `h264_nvenc [nvenc]` | Windows NVENC/DXGI，video.cpp:824–865 |
| `h264_qsv [quicksync]` | D3D11VA/QSV，video.cpp:977–1082 |
| `h264_amf [amdvce]` | D3D11VA/AMF，video.cpp:1112–1217 |
| `h264_mf [mediafoundation]` | H.264 设置 hw_encoding=1，video.cpp:1228–1287 |

`libx264 [software]` 发布 `hardware=false`。未知组合保留 implementation，冻结 bool 字段保守发布 false；诊断 `encoder_hardware=null` 和“硬件属性未知”标签区分未知与已证实软件（false）。每个新子进程重置探测状态。Ready 仍要求同进程 integration 事件、有效最终 H.264 选择、真实 TCP/PID、serverinfo、进程存活、普通桌面及取消检查；最终探测失败或绑定失败不能被后续 Found/HTTP 成功覆盖。

本机允许执行以下纯 Python 源码/内存检查：

```bash
python -B tests/media/windows-host/test_encoder_selection.py
python -B tests/media/windows-host/check_static.py
```

Python 日志回放是独立合同模型，静态检查绑定实际配置、完整名称映射、Ready 和清理调用链；实际 Rust Scanner 的分包、stdout、integration、最终失败及未知后端测试位于 crate 单测，必须在云端 Windows 执行。

云端验收需分别保存硬件可用与无可用硬件两类环境的 `HostPrepared`、脱敏 snapshot 和最终选择日志，核对实现名称及硬件属性；继续运行原生命周期/取消重启、端口冲突、真实 probe 失败和进程异常场景。普通 hosted 环境按上游探测结果允许软件回退。硬件机器实际编码和端到端播放仍需独立证据；本次合同没有提高帧率上限，120 FPS 尚未完成。

## Windows 正式客户端启动配置

正式入口在首次异步等待前冻结共享偏好及 revision，拿到本次可信 host offer 后重新读取本机 capabilities，再按同一 codec record 联合校验完整模式。默认仍是 H.264、1280×720@30、8000kbps、8-bit SDR、packet_size=1024；超清预设为 14000kbps，自定义网络预算为 2000–500000kbps，越限拒绝。音频取双方实际交集，初始播放音量保持 0。等待或播放期间保存返回 SavedForNextStart，仅供下一次新批准连接使用。

Windows host 通过 integration2 的完整逐档探测发布连续通过的 720p 候选包络。客户端使用 Moonlight AUTO 逐候选初始化和真实后端诊断；当前来源 `moonlight-ffmpeg-h264-auto-sample-v1` 的固定720p60样本跳过目标帧率调度配置，因此客户端仍只开放默认720p30。旧 INT_MAX 来源同样只保留默认档；60/90/120/144 继续给出双方证据与拒绝原因。能力中的 hardware 与 GPU 名称不能替代当前 session 的实际硬解记录。

正式 WindowsSinkOptions.prefer_d3d11va=true 沿已有 WindowsSinks → Video::run 进入 Moonlight VDS_AUTO，尝试硬件并保留上游软件回退；native_input=false、默认静音和原 renderer/pacer/帧身份逻辑保持原合同。AUTO 选择结果需在真实同 session 观察 AVHWDeviceContext 类型、adapter 与解码帧。

OperationAccepted 只进入 Submitted，实际首帧只进入 StreamingUnconfirmed。ConfirmedStream 及编码尺寸、目标 FPS/码率、decoder 实现没有实际回执时保持 null。网络预算与 Sunshine 按 FEC、音频及开销计算的编码目标不同。当前 changeCurrent 返回 Unsupported，保持当前 target、授权、Surface 与播放；同批准动态重启依赖 S1。Windows 高帧率能力发布依赖 S2 的受控精确 tuple probe 和实际 session 回执，120/144 性能还需要 GPU、活动显示及源新帧至呈现的同 session 云端证据。

本机静态检查：

```bash
python -B tests/media/windows-host/test_stream_config.py
```

`io.github.chenming0v0.oreach.desktop.media.shared.WindowsStreamConfigurationTest` 属于 Windows 必需 JUnit 类，该类当前源码中的测试方法必须全部实际通过。正式 `scripts/release_media/windows_platform_tests.py` 从源码枚举完整平台测试并拒绝缺项/跳过，局部 `tests/media/app/windows/run_cloud.py --role unit` 也已包含该类。配置测试仅云端执行：

```bash
./gradlew :desktopApp:test --tests '*WindowsStreamConfigurationTest' --tests '*WindowsMediaPlatformPortTest' --tests '*SharedMediaMappingTest' --tests '*TailnetMediaPlatformPortTest' --tests '*WindowsRemoteSurfaceTest'
```

Windows 构建仍走正式 `windows-control2.yml` 与同 SHA producer。配置测试覆盖默认/14000kbps、五处启动等待中的保存、新批准重连、能力不可拼接、INT_MAX 拒绝、错误与迟到回调、回收重试及 Unsupported 不停流。云端继续跑默认720p30两轮正式配对、AUTO 实际软件回退、解码/呈现、音量、观看/控制、失焦 ReleaseAll、stop/join 和新批准重连；保留 renderer、B-frame reorder、下述 host 生命周期/端口/PID/取消/证书门槛。普通 hosted 功能通过不计为硬解或 120FPS 性能通过。

## 构建与运行

构建 owner 先把 `host/windows` 加入 `engine/Cargo.toml` 的 members。不要添加独立 `[workspace]` 绕开根配置。

```bash
cargo test --manifest-path engine/Cargo.toml -p oreach-host-windows --target x86_64-pc-windows-msvc
cargo build --manifest-path engine/Cargo.toml -p oreach-host-windows --example windows-host-harness --target x86_64-pc-windows-msvc
cmake -S tests/media/windows-host -B build/host-os-window
cmake --build build/host-os-window --config Release
python -m pip install psutil
python tests/media/windows-host/run_lifecycle.py --harness C:/build/windows-host-harness.exe --install C:/build/package --output C:/evidence/host-run-1
```

`run_lifecycle.py` 在新的中文空格路径复制随包 host，使用不同 CWD，执行真实启动、PID/serverinfo Ready、停止、证书持久化和第二次启动、armed 后取消重启、端口占用、启动中 interrupt、Sunshine 异常退出、父进程 crash 后 Job 清理。输出 `lifecycle.json` 和脱敏错误日志。失败仍写报告并非零退出。这份结果只证明 host 生命周期，不证明远端呈现或输入闭环。

## 公共 client 与 OS 联合 harness

任务51的 `tests/media/protocol/native_client.py` 作为只读依赖；使用已构建的公共 client DLL，不复制或另造 GameStream 配对。

```bash
python tests/media/windows-host/run_protocol_os.py --harness C:/build/windows-host-harness.exe --install C:/build/package --library C:/build/oreach_media_client.dll --window C:/build/oreach-host-os-window.exe --output C:/evidence/host-protocol-os
```

该脚本执行真实错误 PIN、无换行提示等待期间取消、正确配对、真实 applist、恢复持久证书、30秒访问单元接收、系统输入与第二次连接。输出 `protocol-os.json`、`window-current.json` 和 `received.h264`；`presented_frames=0` 明确表示此脚本采用压缩数据 sink。平台实际呈现和输入后的画面回传仍由04/05 sinks的E2E确认。报告收集仅白名单 JSON/码流/脱敏日志，**不要归档私有 host 状态目录**。

## OS 证据窗口

```bash
C:/build/oreach-host-os-window.exe C:/evidence/window-current.json
```

窗口自己生成 nonce，WM_TIMER 增加帧号，显示色块、按钮、文本框。JSON 文件是原子替换的本地只读证据接口，包含 HWND/PID、nonce、帧号、按钮和文本区域屏幕矩形以及实际收到的系统事件计数。读取时允许短暂重试文件共享冲突。证据窗口没有客户端消息/HTTP 控制入口，`observed` 只来自 Windows 消息循环。

保存输入前快照，通过公共 client 的真实 LiSend 调用移动、点击、滚轮、按键 down/up 和随机 Unicode 文本，再保存输入后快照：

```bash
python tests/media/windows-host/verify_os_evidence.py --before C:/evidence/before.json --after C:/evidence/after.json --expected-text "云端输入随机串" --output C:/evidence/os-input.json
```

同时由 Windows/Android client 保存真实呈现目标截图，检查相同 nonce、递增帧号和输入后的变化。默认720p30持续30秒、至少60个不同已呈现帧、首帧≤10秒。不能用窗口本地截图、host ready 或 input accepted 代替远端呈现证据。

## host harness JSON 行协议

启动参数：`windows-host-harness INSTALL_ROOT DATA_ROOT BASE_PORT`，均为本机路径。stdin 一行一个 JSON；stdout 一行一个响应/事件。包含 PIN 的请求仅写私有管道，不保存完整请求日志。所有命令可带 `request_id`。

- `prepare`：可选 `display_id`，立即 accepted，后台返回完整 `HostPrepared` 或 `MediaError`。
- `bind_local`：将测试直连租约绑定到当前 endpoint。此测试租约不构成认证或 QUIC 证据。正式 E2E 应由管理器传入实际 `GameStreamRoute` 和认证 lease。
- `arm`：`attempt_id` 与 `request:{client_unique_id,client_name,pin}`；立即 armed，不等 getservercert。
- `pin`：`request` 为冻结 `PairingPin`（schema_version=1、media_id=1、generation=1、attempt_id、pin）。后台等真实提示；返回 submitted 仅证明写入。
- `completed`：`message` 为冻结 `PairingMessage`（session_id=local-os-harness、media_id=2、generation=1）。只转发公共 client 实际密码验证后的结果，不自行伪造 success。
- `cancel_pairing`：`attempt_id`，快速取消，后台关路由并重启；`wait_ready` 等待恢复，之后重新 `bind_local` 和新 attempt。
- `snapshot`（含实际 PID、提示计数和允许的诊断标签）、`interrupt`、`revoke`、`stop`、`crash`、`exit`。

`prepare`/`pin` 在独立调用线程等待，stdin 控制线程仍可发 cancel/stop。事件只允许 host_active、pairing_submitted、pairing_verified、error、stop_requested；没有冒充 client 的 frame_presented。

## 公共 client/QUIC 集成必跑场景

1. 真实租约→host.prepare→route.open→host.bind_route→发布 offer；应用初始 ID 为 null。公共 client 配对后读取真实 applist 唯一匹配 Desktop，再 launch 实际 ID。
2. pair.prepare→arm 返回→pair.armed→getservercert→后台 submit→client 验证→completed→画面与输入闭环。管理 B+1 不转发。
3. 错 PIN：host 的 prepare/PIN 为同一值，公共 client 故意用另一 PIN 执行上游挑战；必须上游失败、不得保存证书，host 收失败 completed 后重启。不能只调用 host 本地 PIN 不一致校验冒充错 PIN 握手测试。
4. 客户端发 getservercert 后，在无换行提示等待期间 cancel；确认旧请求断开、旧 PID/端口退出、状态证书不变、新 attempt 可以完整配对。另测提交 PIN 后半途断线/超时。
5. 对错误 client_unique_id 的真实 getservercert 不提交 PIN，返回 pairing_ambiguous 后恢复。
6. 普通窗口相对/绝对鼠标、点击、双向滚轮、按键 down/up、Unicode；停止后不再接受输入，已按下键由上游 reset 释放。锁屏/安全桌面明确停止。管理员窗口不能只凭 accepted 标成功。
7. 配对证书已保存后的第二次连接；可沿已验证证书跳过新 PIN。主动拔显示应停止且不输出黑帧假成功；无显示 prepare 返回 capture_unavailable。
8. Stereo 模式需要真实默认 WASAPI 端点。检查实际音频捕获/播放证据；本模块的 probe 不作为采样统计。

以上整合场景需要51公共client、04/05 sinks、02/49真实控制路由与交互 runner，由主代理装配执行。本目录不包含替代媒体协议或替代 QUIC 的假实现。
