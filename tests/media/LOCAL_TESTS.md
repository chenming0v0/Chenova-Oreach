# 本地媒体控制器测试入口（非 CI）

本清单仅用于 Windows 本地、无窗口、离线地编译并运行 `video_protection` 与 `video_fec_*` 的独立控制台测试。它不接入 CMake/CTest、CI 或打包流程，也不构建 Sunshine、Moonlight、应用或真实媒体链路。命令只依赖本仓源码和对应 C++ 标准库；编译器须为 PATH 中可用的 `g++`（建议 GCC 12+，支持 C++17/20）。每条命令从 `Chenova-Oreach` 子模块根目录执行，生成的 exe 放在 `%TEMP%`，不会写入仓库。

> [!IMPORTANT]
> 以下命令由用户/主会话在相关改动全部完成后按需执行；执行结果以对应版本的原始输出为准。不要把源码模型输出称作真实网络测量。

## 命令

每项单独运行。只有编译成功才执行生成的控制台程序；测试失败会保留非零退出码。

### 1. 共享视频保护包装器与兼容回归

```powershell
$exe = Join-Path $env:TEMP 'video_protection.exe'
g++ -std=c++20 -O2 -Wall -Wextra -pedantic tests/media/protocol/video_protection.cpp -o $exe
if ($LASTEXITCODE -ne 0) { throw 'video_protection compile failed' }
& $exe
if ($LASTEXITCODE -ne 0) { throw 'video_protection failed' }
```

### 2. RS 分块与纠错包比例

```powershell
$exe = Join-Path $env:TEMP 'video_fec_blocks.exe'
g++ -std=c++20 -O2 -Wall -Wextra -pedantic tests/media/protocol/video_fec_blocks.cpp -o $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_blocks compile failed' }
& $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_blocks failed' }
```

### 3. 独立纠错速率控制策略

```powershell
$exe = Join-Path $env:TEMP 'video_fec_rate.exe'
g++ -std=c++20 -O2 -Wall -Wextra -pedantic tests/media/protocol/video_fec_rate.cpp -o $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_rate compile failed' }
& $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_rate failed' }
```

### 4. 反馈载荷编解码与序号边界

```powershell
$exe = Join-Path $env:TEMP 'video_fec_feedback.exe'
g++ -std=c++17 -O2 -Wall -Wextra -pedantic tests/media/protocol/video_fec_feedback.cpp -o $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_feedback compile failed' }
& $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_feedback failed' }
```

### 5. 接收端短窗统计

```powershell
$exe = Join-Path $env:TEMP 'video_fec_receive.exe'
g++ -std=c++17 -O2 -Wall -Wextra -pedantic tests/media/protocol/video_fec_receive.cpp -o $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_receive compile failed' }
& $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_receive failed' }
```

### 6. 确定性策略回放模型

```powershell
$exe = Join-Path $env:TEMP 'video_fec_replay.exe'
g++ -std=c++20 -O2 -Wall -Wextra -pedantic tests/media/protocol/video_fec_replay.cpp -o $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_replay compile failed' }
& $exe
if ($LASTEXITCODE -ne 0) { throw 'video_fec_replay failed' }
```

该回放调用生产 `VideoProtection`（及其块/速率策略），使用固定合成丢包、突发、容量与队列模型，并根据模型收到的数据/校验包数量估计未恢复帧；它不执行真实 RS 字节解码、媒体编解码、socket 传输或实际链路测速。回放有针对随机-only、容量骤降/恢复及 serial-path 突发场景的模型门槛；serial-path 对每秒一次的 4/8/16 包强制突发，分阶段输出实际注入帧数、其中未恢复帧数与恢复率，并要求充足容量最后稳定一分钟的突发帧恢复率至少 90%，防止保护在相邻突发间过早撤回。旧 mixed burst 输出保留追溯且不作为通过门槛。成功退出只代表合成策略模型条件通过，不是媒体回环结果或用户网络实测。

## 额外离线检查入口

这些命令供主会话在所有相关改动完成后选择执行。Cargo `--offline` 会拒绝获取未缓存依赖；若锁定依赖未缓存，命令应报错并停止，不要去掉该选项或改用会联网的命令。需预先已有 Rust 1.100.1 和项目锁定依赖缓存。命令从超仓根目录运行。

### 传输队列容量与本地生命周期单测

只运行 `oreach-media-transport` 库内被 `engine/media-transport/src/limits.rs` 引入的 `tailnet_video_queue` 定向单测，不启动 Tailnet/网络服务：

```powershell
cargo +1.100.1 test --offline --locked --manifest-path Chenova-Oreach/engine/Cargo.toml -p oreach-media-transport --lib limits::tailnet_video_queue::burst_resize_and_directional_diagnostics
```

### Rust DTO/schema 合同测试

运行 media-api 的固定合同 integration test，覆盖序列化 DTO 与生成 schema 的本地合同；不启动应用或网络：

```powershell
cargo +1.100.1 test --offline --locked --manifest-path Chenova-Oreach/engine/Cargo.toml -p oreach-media-api --test contract
```

### Rust media-client/FFI crate 类型检查

仅对 media-api / media-client / ffi 的 Rust library 做离线 `cargo check`，不运行测试、装载原生媒体库或启动客户端；`--locked` 防止改 lockfile：

```powershell
cargo +1.100.1 check --offline --locked --manifest-path Chenova-Oreach/engine/Cargo.toml -p oreach-media-api -p oreach-media-client -p oreach-ffi
```

该命令不编译 `native/*.c` 或 Sunshine/Moonlight staged patch；这些原生代码仍需其专用后续构建环境才能验证。不能把 Rust crate 类型检查称为原生 FFI 编译通过。

## 范围与限制

- 这六项均为独立源码入口；测试源和生产头由各自作者维护，本清单不改变它们。
- 上述 Cargo 入口仅在预缓存依赖可用时离线运行；不运行此目录中需包内应用/依赖、Android 工具链、桌面、设备、网络或外部固定上游源码的集成/云端测试。尤其不把既有 `protocol/CMakeLists.txt` 的 CTest 项目或文档中的 Sunshine harness 命令当成本清单入口。
- 这里没有安装、下载或联网步骤。若本机没有合适的 `g++` 或 Rust 1.100.1/缓存依赖，先由用户决定工具链；不要由本入口安装工具。
