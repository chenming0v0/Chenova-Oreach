# 随包 Windows Sunshine host

`WindowsHost` 实现冻结 `oreach_media_api::HostBackend`，构造注入本机 `HostPaths` 与 `Arc<dyn GameStreamRoute>`。H.264 8-bit SDR 默认跟随所选显示器的像素尺寸，默认 30fps。30/60/90/120/144逐档以实际配置与IDR探测生成保守能力；HEVC Main 与 AV1 Main8 只有在锁定版实际硬件 encoder 对应模式配置、图像转换与 IDR 检查通过后才逐个精确模式提供。H.264 保留软件回退，高级格式不把软件或未知实现发布成硬件能力；静音或经 WASAPI loopback 初始化确认的 Stereo。音视频、加密和输入协议均由固定 Sunshine 实现。

Windows host 现在按实际可探测格式构造能力：H.264 按每个尺寸从 30fps 起连续成功的模式发布兼容上限；HEVC/AV1 仅逐条发布成功的精确 SDR8 `(codec,width,height,fps)` tuple，且要求已识别硬件 encoder。配置开关、候选名称或客户端解码能力本身都不是能力证据。真实 RTSP configured 观察需携带同一 codec 并匹配本轮 probe 表，回执前还会核对实际会话格式。精确矩阵和 stdout 字段见 `upstream/STREAM-MODES.md`。

## 管理器装配

```rust,ignore
let concrete = Arc::new(WindowsHost::new(
    HostPaths::new(&install_root, &application_data_root)?,
    routes.clone(),
)?);
let host: Arc<dyn HostBackend> = concrete.clone();
let prepared = host.prepare(request, operation).await?;
// routes.open 消费真实认证 SessionLease、host role、prepared.offer 与 endpoint。
concrete.bind_route(&prepared.context, route.clone())?;
// 发布 offer 后用 arm_pairing 绑定该会话的客户端证书，并将返回的主机证书交给客户端。
// 经认证控制邮箱收到 client 上游验证结果后调用：
concrete.pairing_completed(lease, completed_message).await?;
```

`cancel_pairing` 快速使 attempt 失效、取消 route。后台 `routes.close` 等待路由回收，再停进程、重启、重新校验 Ready；保留 state 和证书。`prepared()` 在恢复期间为 None，恢复后返回新快照，管理器必须重新 open/bind route 后才允许新 attempt。每个 context 的 attempt_id 不复用。正常 stop 幂等，失败保留 session/busy 可再次 stop。停止会先关闭路由，再通过上游 SIGINT 退出并 join 输出线程，超时终止 Job；stop 等到子进程句柄有信号、协商端口可重新绑定（端口最多等 2 秒）才返回，紧接着的 prepare 可以直接使用同一组端口。

路由 close future 在本模块专用线程 `futures_executor::block_on`。路由 owner 应返回已在所属运行时安排的 join/完成 future，不能依赖调用线程存在 Tokio reactor。BackendEvents 只能投递，不可同步回调 host.stop。

首次 app_id 为 null；名称 Desktop 来自实际 apps 配置。公共 client 读取双向 TLS 连接上的 applist 并发布 ApplicationSelected，host 不猜 ID。只以 `CLIENT CONNECTED` 且本 PID 三路 UDP 绑定确认后发 HostActive，不发 FramePresented。

Windows `display_id` 直接使用 `enumerate_displays()` 返回的 GDI 输出名；09的 IDD 创建后同样重新枚举并传入实际独立输出名。本模块不创建或修改 `virtual_display.rs`。

## 构建与打包

由构建 owner 注册 `engine/host/windows` 到 workspace；依赖详见 Cargo.toml，不将 UCRT64 库链接进 MSVC Rust。上游源码必须为 `738edb646494753fed1a4e4155389ae8e6e11fba` 且完成锁定子模块与依赖获取。

云端 UCRT64 中配置局部 `CMakeLists.txt`，传入 `OREACH_SUNSHINE_SOURCE`；ExternalProject 依次严格校验补丁、构建 sunshine/web-ui、暂存运行物。`OREACH_SUNSHINE_EXTRA_CMAKE_ARGS` 传入构建 owner 的固定依赖路径/离线参数。设置 `LIBVIRTUALHID_BUILD_WINDOWS_DRIVER/BROKER/TOOLS=OFF`、`BUILD_TESTS=OFF`、`BUILD_DOCS=OFF`、`SUNSHINE_ENABLE_TRAY=OFF`。不运行 release 安装器、服务注册、驱动或防火墙脚本。

随包路径：

- `resources/media/sunshine/sunshine.exe`
- 同目录 `oreach-host-build.json`，固定 revision 与 integration=2
- `assets/`：实际构建 WebUI、shaders、Desktop封面及上游公共/Windows资源
- 实际 PE 审计所需 DLL。特别补齐上游通过 LoadLibrary 使用的 `zlib1.dll`；不能只扫描静态 import table。本地 stage 复制构建根 DLL，构建 owner 仍需补齐并审计依赖。
- `LICENSE.Sunshine`，发行总许可清单需同时包含 GPLv3、libvirtualhid MIT/HIDMaestro MIT 及实际媒体依赖许可；完整源码资产包含本补丁和所有锁定源。

CMake 不负责全局 CI、安装器或发行清单。Windows 10 1903+ manifest 使用 UTF-8 ACP，配合 CreateProcessW/绝对路径支持中文空格路径。`HostPaths::new` 接收安装根与应用数据根。配置/state/key/cert/Web凭据和辅助持久状态在 `APP_DATA/media/host-windows/`，ACL 仅当前用户与 SYSTEM，目录锁排斥另一个实例。私钥按 ACL 策略保存，供上游直接加载；管理口令在上游内部随机生成，仅保存上游 salted hash。持久身份不随每次 prepare 清空。

`sunshine.conf`、`apps.json`、`sunshine-private.log` 在完整停止后清理；本机证书、私钥和管理凭据保留，本次授权的客户端证书随会话清除。应用日志仅输出允许的诊断标签和退出/Win32错误码，不转存请求、PIN、rikey或私钥。

## Ready 与能力限制

prepare 校验活动显示、普通输入桌面、资源/构建标记与实际编码探测；内核 IP Helper 核对 HTTP/HTTPS/RTSP/WebUI 监听所属 PID，加真实 serverinfo 和证书指纹后返回。Sunshine 三路 UDP 在 launch 时才出现，HostActive 时再核对。启动前端口 preflight 仅用于尽早报告，最终 bind/Ready 仍是权威结果；端口被占用时最多等待 2 秒（期间可取消），仍被占用才返回 port_in_use。

没有活动显示返回 capture_unavailable；H.264 baseline 的 `Found H.264 encoder` 记录固定上游实际选择。各格式实际 encoder/backend 身份及模式以完整 probe tuple 为准，configured 事件再报告实际 session codec 与编码参数。只有完整精确模式轮次成功后才发布能力，候选日志不构成 Ready。未知实现保留名称，但不宣称高级硬件能力，并在诊断中标记未知。已运行时检测显示拔除、锁屏/安全桌面、lease 撤销或进程异常，关闭路由并停 host。Windows 桌面发行版在正常启动时取得管理员权限。每次连接或重连启动的 Sunshine 都继承同一权限，获准的键鼠输入可以操作交互桌面上的任务管理器等管理员窗口。

## 启动配置与自动解码边界

正式 Windows 客户端在首次等待前冻结共享偏好，以本次可信 offer 和本机 decoder 能力核验后提交真实 ClientStart。默认跟随被控屏，使用 30fps 和 8000kbps，超清为 14000kbps；2000–500000kbps 是客户端网络预算策略。Sunshine 根据 FEC、音频和开销计算编码目标，客户端不会把请求预算回填为已确认的编码目标。保存偏好仅对下次连接生效。

客户端正式装配使用 Moonlight VDS_AUTO，尝试硬件并保留软件回退；默认音量为 0，native_input=false。AUTO 请求、GPU 名称和能力 hardware 字段均不等于实际选中硬解，须由同 session 的 AVHWDeviceContext/adapter 和帧证明。OperationAccepted 与首帧分别表示已提交和开始呈现，不能充当远端编码参数回执。

Sunshine 逐个探测活动显示器的原始尺寸和 1280×720 兼容档。每个尺寸只公布从 30fps 起连续通过编码及 IDR 验证的帧率。控制端按所选显示器和本机解码能力协商，回执与统计保留实际尺寸。

云端命令、配置测试必需类、生命周期 runner、真实 OS 窗口和媒体闭环接入方法见 `tests/media/windows-host/README.md`。
