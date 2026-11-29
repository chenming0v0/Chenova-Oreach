# Moonlight 公共客户端装配与验证

本目录对应任务51。协议实现为 `engine/media-client`；公共 ABI 直接消费任务45的头和 Rust native 类型。common-c 只静态编入一个 `oreach_media_client` 动态库。桥文件保留任务书 `.c` 路径，CMake 明确按 C++17 编译；上游 libgamestream/common-c 保持 C11。C ABI 不暴露 C++ 对象。

## 固定源码与构建

1. 构建 owner 用46的 `scripts/media/fetch_sources.py` 获取、验哈希、装配子模块，得到 `build/media-sources/sources`。不要把本机 `.temp` 路径放进构建。
2. `dependencies.json` 记录客户端实际依赖。新增 nlohmann/json 3.11.3 commit `9cca280a4d0ccf0c08f47a99aa71d1b0e52f8d03`，SHA256 `0dbc5e40a01ff142e7e68c03e85247a4dcede2f592d12d3677dee3664d17975a`，由构建 owner 合并到46锁及源码资产。没有此头文件时 CMake 明确失败。
3. 在构建副本应用本任务补丁。输入 tree 保持46校验账本不变：

```bash
python -B tests/media/protocol/prepare_sources.py \
  --sources build/media-sources/sources \
  --json-source build/media-sources/sources/nlohmann-json \
  --output build/media-protocol-sources
```

`series` 顺序为 Embedded、common-c。patch 路径含 `moonlight-embedded/` 或 `moonlight-common-c/` 前缀；若采用标准 patch，工作目录是源码包的共同父目录，`patch -p1`。不要按46当前的“每包根目录”直接应用这两份补丁。`prepare_sources.py` 用严格上下文和 hunk 长度核验，不调用 Git，不接受模糊匹配。

4. OpenSSL 3.5.4、curl 8.16.0（OpenSSL backend）、Expat 2.7.3 从46锁构建到同一目标前缀。common-c 的 ENet/nanors 从它的已装配子目录编译，不另加第二份。Windows 原生目标使用 UCRT64 GCC，Rust 引擎继续 MSVC。Android 使用 NDK28.2.13676358、API24，分别 arm64-v8a/x86_64。
5. 以下命令仅在云端 CI 执行：

```bash
cmake -S engine/media-client -B build/media-protocol -G Ninja \
  -DOREACH_MEDIA_SOURCES="$PWD/build/media-protocol-sources" \
  -DCMAKE_PREFIX_PATH="$MEDIA_DEPENDENCY_PREFIX" \
  -DCMAKE_BUILD_TYPE=Release -DOREACH_PROTOCOL_TESTS=ON
cmake --build build/media-protocol --target oreach_media_client oreach_protocol_client
ctest --test-dir build/media-protocol -R 'protocol-(c-)?abi' --output-on-failure
```

Android 另传 NDK toolchain、`ANDROID_ABI`、`ANDROID_PLATFORM=android-24`。所有依赖也必须为同一 Android ABI。主目标加 16KB segment alignment。APK native 库装配、依赖 DLL/.so 打包归构建 owner。

## Rust 消费与平台接线

根 workspace 由集成 owner 登记 `media-client`，不能给本 crate 加独立 `[workspace]` 规避归属。内部运行要求 Tokio rt/time/sync；原生阻塞调用进 `spawn_blocking`，控制 future 被丢弃不会提前释放回调资源。

```rust
use oreach_media_client::{MoonlightClient, NativeLibrary};
// 安装资源路径由可信本地装配给出，不来自远端JSON。
let library = unsafe { NativeLibrary::load(&installed_protocol_library)? };
let backend = MoonlightClient::new(library, pairing_control, secret_store, platform_sink_factory);
let media_id = backend.start(client_start, operation).await?;
```

`NativeSinkFactory` 是注入依赖，需要04/05与最终 registry owner 实现：

- `capabilities()` 调用实际平台探测；不能只看 DLL 是否存在。
- `create(surface_id, context, options, events)`：调用 `oreach_media_acquire_surface_v1`，保留 pin，再调用 `*_sinks_create_v1`，按值返回 VideoSink/AudioSink 表。options 用于静音和平台音频策略。不要把 SurfaceId 转成原始指针。
- `NativeSinkOwner` 是 unsafe trait：实现承担 userdata、平台库、registry pin 的寿命和并发保证；`close()` 在协议 stop/join 后调用，完成 `*_sinks_destroy_v1` 再 release pin。失败保留 owner 以便重试；成功后重复 close 幂等。
- 本模块没有注册函数的空实现。缺注册表/平台库时 factory 返回真实错误。
- 注册表撤销时调用 `ClientBackend::interrupt`，再 await stop。管理器在 client stop 完成后 close RouteLease、停止 host；client 不抢占02的 route join 所有权。

`PairingControl` 由认证控制流管理器提供：`prepare→armed→getservercert→完整上游验证→completed`。随机 unique ID 在本地安全存储生成一次，命名空间与冻结合同一致；每次 attempt/PIN 使用系统随机源。客户端对会话/路由租约持续检查，撤销会唤醒配对和原生 HTTP/建流。

C ABI 顺序：create→configure→pair（已 armed）→list_apps（两次缓冲读取同一快照）→launch→start→input/request_idr→interrupt→stop→destroy。configure 占用单进程 common-c 活动名额，失败后仍调用 stop/destroy；sink cleanup 失败保留名额。resume 仅允许实际 serverinfo 的 currentGame 与选择应用相同。Rust 遇到 launch 的 busy 会显式尝试该受限 resume。

输入整批预校验后入256事件有界队列；release_all/stop 释放追踪的键、按钮、触摸，随后上游 stopInputStream 排空已入队数据。触摸优先上游 feature flag，缺失时仅在 host 公开绝对鼠标和按钮能力时使用单指鼠标回退。accepted_count 表示本地入队，OS落点由平台端到端测试确认。

视频回调复制所有 LENTRY 得到完整 AU，保留 SPS/PPS/VPS、frame index、PTS、keyframe、色彩。sink 返回前再次复制到自己的队列；不得保存借用指针。NeedIdr 走 DR_NEED_IDR；平台异步 IDR_REQUESTED 走管理队列。只有平台能发 FRAME_DECODED/FRAME_PRESENTED。协议 STATISTICS 是接收计数来源，管理器合并统计时必须按生产者保留平台 decoded/presented/played 计数，不能用协议包中的零值覆盖平台计数。

## 云端真实协议回归

纯 C 的 `oreach_protocol_client --abi` 验证结构布局及真实 create/start错误/stop/destroy；传 config、pair、launch JSON 文件时运行完整配对建流并把 AU 写入文件。PIN 文件仅存私有 CI 临时目录；可执行参数只带文件名。

Python `abi_harness.py` 使用 ctypes 调用真实 DLL/.so，覆盖 invalid state/无效route/second busy/active destroy/stop幂等/名额重用/stale handle。`native_loading.rs` 使用 MSVC Rust libloading 加载 UCRT64 DLL，要求：

```bash
OREACH_PROTOCOL_LIBRARY=/absolute/path/oreach_media_client.dll \
  cargo test --manifest-path engine/Cargo.toml -p oreach-media-client --test native_loading
```

`sunshine_harness.py` 启动包内 Sunshine，不需要另装 Moonlight。要求可捕获桌面、可用系统音频和包内 ffprobe；无条件则测试失败。Windows 交互 runner 可直接执行；Linux 云端可用有权限的 X11/Xvfb 与 PulseAudio 测试桌面，不能把仅编译通过计为画面通过。

```bash
CI=true python -B tests/media/protocol/sunshine_harness.py \
  --library /absolute/path/oreach_media_client.dll \
  --sunshine /absolute/path/sunshine.exe \
  --ffprobe /absolute/path/ffprobe.exe \
  --output build/protocol-evidence --seconds 30
```

覆盖真实错PIN、正确PIN、DER持久化、新对象恢复、真实applist、launch/RTSP/common-c、H.264/Opus接收、输入入队、IDR、第二流busy、start中interrupt、重连及host换证书。取消用真实launch之后的本地停滞RTSP端口验证。`received.h264` 用 ffprobe 解析。证据明确 `presented_frames=0`，不代替04/05 renderer真实呈现和OS输入闭环。只归档 `evidence.json`、`received.h264` 与ABI证据，`private-host/` 包含测试私钥，不进入公开资产。

单独 launch/common-c 参数一致性由 `check_launch_contract.py` 对固定上游代码和参数赋值检查，真实加密 RTSP 建流进一步验证同一 rikey/IV 可用。

common-c 的 `decodeAndPlaySample(NULL, 0)` 是丢包标记，桥跳过该标记并继续流，不计为实际收包。目前 Windows sink 拒绝空 Opus 包，Android 可交给 libopus；v1 公共客户端统一只送实际包，缺失时由播放端欠载处理。若要统一传递 PLC 标记，需平台 owner 同步确定空包语义及精确 samples_per_frame，不能直接透传到现有 Windows sink。

## 本机允许的静态验证

```bash
python -B tests/media/protocol/check_static.py
python -B tests/media/protocol/check_launch_contract.py --patched-sources /absolute/build-copy
```

可选 `check_static.py --dependency-path <Python wheel目录> --patched-sources <已补丁源码>` 使用 tree-sitter 检查 C11/C++17/Rust 语法。它只读公共合同并核对 ABI、符号、LF/BOM、Python AST、TOML、源码语法；不等同于目标平台编译。报告列出实际执行记录和精确文件清单。

## 来源与许可

- `client.c/xml.c/mkcert.c` 从 Moonlight Embedded 固定版本提取，保留原版权和 GPL-3.0-or-later；新增 SPDX 不替换许可正文。挑战哈希核对依据固定 Moonlight Qt `nvpairingmanager.cpp:349–369` 的既有流程，使用 OpenSSL。
- common-c b618ef 保持 GPL-3.0-only；补丁只改终结线程 join、取消等待和目的端口 hook。TCP统一 connect、ENet control/RTSP、视频/音频 UDP ping、用于本地地址探测的 UDP connect 都经过 mapper；冻结 v1同base，不宣告支持异base路由。
- 新独立桥、Rust调度、测试为 AGPL-3.0-only。ENet/nanors/nlohmann-json/Expat 为 MIT；OpenSSL Apache-2.0；curl 按其 COPYING。实际包的 LICENSE/源码资产/SBOM 由46构建 owner 汇总，补丁和被使用源码必须随同发布。
