# 云端媒体构建与验收

所有编译、应用运行和媒体测试只在真正 GitHub Actions 云端执行，禁止使用 hei1491 作为 runner。构建工作目录必须新建，产物与实际运行证据分别记录状态。

## 入口

- `media-source-control2.yml`：来源/许可/归档回归、固定来源与平台补丁、受控 Sunshine 构建、SAL 排除和 PE 依赖审计；独立 `protocol-mtu` job 测量固定 Opus/ENet 实际包长。可以独立 dispatch，也供媒体 workflow 调用。
- `media-control2.yml`：Windows UCRT64 客户端、C/Python ABI、renderer、MSVC Rust native_loading、Kotlin；双 ABI Android host/client/protocol 编译；x86_64 AVD ABI 与正式 App 客户端 instrumentation；可选云端交互验收。
- 最终门禁要求所有构建和真实交互 job 成功。缺少已登记的云端交互资源时失败；静音 renderer 和局部 ABI 不能计作系统音频或完整媒体闭环通过。

```bash
# 仅在 GitHub UCRT64 shell；固定当前 MSYS2 的解释器，避免命中 WSL bash。
export OREACH_MSYS2_BASH="$(cygpath -am /usr/bin/bash.exe)"
python -B scripts/media/build.py --target windows-x64 --profile release
python -B scripts/media/windows_clients.py
python -B scripts/media/cloud_checks.py --bundle build/media-release-clients --output build/media-hosted-evidence

# 仅在 GitHub hosted Linux；两个 ABI 各自使用独立 work/output。
python -B scripts/media/android_dependencies.py --abi arm64-v8a --ndk "$ANDROID_HOME/ndk/28.2.13676358" --work build/media-ndk-arm64-v8a --output build/media-release-arm64-v8a
```

`build.py --component native-clients` 可选择客户端构建；用 `--work`/`--output` 指定与 Sunshine 不同的新目录。Android 的 `--component ndk-dependencies` 同时要求 `--ndk`。正式 Android 测试 App 由 `android-client` job 调用 `android_app.sh` 构建。

## 来源、签名与重放

`third_party/media/upstreams.lock.json` 固定 36 个来源及集成文件 hash。Sunshine 在应用 Windows 补丁前保存 `prepared/sunshine-android-base`，再按任务56固定文件 hash 和 Android 专用补丁生成 `prepared/sunshine-android`。两个准备树和 Windows 来源树均入完整文件账本。Moonlight 保留独立 `prepared/protocol`。

Android 新增 Boost 1.92.0 官方完整 CMake 归档，固定发布 SHA256、superproject commit 和 172 个内含 gitlink revision，许可证为 BSL-1.0。host 复用固定 OpenSSL/curl/Opus/ENet/nlohmann-json；FFmpeg 仅在真实 NDK configure 后安装公共及生成头。依赖使用静态 PIC 构建，Boost 的 CMake 目标携带传递头文件与链接依赖。

Windows 客户端从锁定源码编译 OpenSSL/curl/Expat、SDL2/Opus、FFmpeg/x264。OpenSSL/curl 为静态库；SDL/Opus/FFmpeg 为随包 DLL。关闭 FFmpeg 自动探测；运行库依据 PE imports 递归补齐。pkg-config 前缀改为相对 `pcfiledir` 并记录变更 hash。

两个 Windows job 各自产生 `windows-expanded-lock.json`。首次为 `bootstrap-review-required`，实际下载、签名、源码实体和许可检查全部成功后才输出；审核后传入 `clients_expanded_lock` / `sunshine_expanded_lock`。所有 binary/source 包继续调用真实 `pacman-key --verify`，重放包也先验签再安装。`signature-logs` 保存命令、原始输出、退出码和包/签名 SHA256，坏签名导致失败。`observed-packages.json` 仅为诊断。

验签从同一MSYS2的`pacman-conf`取得官方公钥环与信任库，复制到单进程顺序使用的临时目录，设置`lock-never`以满足pacman 6.1.0-31的VERIFY检查。禁用自动取钥/更新信任库，保留官方PGP信任链；系统密钥环不变。`pacman-key`成功后，独立GnuPG机器状态还须包含`VALIDSIG`与`TRUST_FULLY`或`TRUST_ULTIMATE`。两个Windows job都先执行真实官方包接受、篡改包拒绝、未受信任自签拒绝三项云端回归；产物保留每项原始日志和`result.json`。

Windows 许可采集由 `windows_licenses.py` 直接读取已验签 binary/source 归档，并再次核对归档 SHA256 与 `.PKGINFO` 的包名、版本、pkgbase、许可声明。按真实包成员采集 `share/licenses` 以及 `share/doc`、`share/icu` 等目录的明确许可文件；完整保留 `spdx:` 表达式，不把表达式当文件路径。缺少安装许可时，优先复用同源码、同版本、同声明的拆分包，否则只取对应源码归档内顶层许可、Debian copyright 及经 PKGBUILD 核对的实际组件许可。Tcl 扩展按二进制实际安装内容选取，普通文档、测试和未使用组件不进入许可目录。

ca-certificates 的 MPL/版权声明取自其对应版本源码中的 `debian/copyright`；该文件引用的 GPL-2 及 LGPLv3 引用的 GPL-3，均从本次已验签依赖包的实际正文补齐。windows-default-manifest 20260815-1 只有原始 PKGBUILD 中的公有领域声明，按版本和配方 SHA256 精确审核，记录为 `public-domain-declaration`，同时完整源码检查要求实际 `genrc.py`。未知版本、空文件、缺少许可或引用正文均失败。

每条 `license_files` 保存输出路径/hash、`role`、来源归档类型/文件名/hash及嵌套成员路径；文件名使用稳定序号以适配 Windows 路径长度。重放必须逐项匹配这些记录，旧采集方式生成的 expanded lock 需重新云端采集审核。`tests/media/build/test_windows_licenses.py --work <新建临时目录>` 是独立纯文件 fixture 入口，也由现有 `test_foundation.py` 云端回归调用。真实包文件审计不能替代新 SHA 的云端验签和 Windows 构建。

`protocol-mtu`从共享锁的四份原始归档准备输入，避免平台补丁改变任务73的源码hash。原有`tests/media/protocol/mtu/run_cloud.py`执行实际Opus编码/AES与双端ENet，必须测得1320及900/1400/576；`media-protocol-mtu-RUN-ATTEMPT`保留来源账本、构建身份、configure/build/test日志与测量结果。该job失败会使复用的来源工作流和最终媒体门禁失败。

完整原生包提供 `BUILD-INFO.json`、`SHA256SUMS`、SPDX、许可、对应源码、构建参数与日志。原生包状态是 `built`，实际运行结果在同次 run 的 evidence artifact。下载后核对源码 SHA、锁 hash、run_id/run_attempt、完整实体集合和文件 hash，拒绝混用旧包。

## Android 构建与运行链

`android-dependencies` 为 arm64-v8a/x86_64 各自使用 NDK 28.2.13676358/API24，编译以下真实产物：

- `liboreach_android_host.so`：固定 Sunshine 核心，10 个 C ABI 导出、隐藏静态依赖、`--no-undefined`、16KiB LOAD 对齐。NDK r28 的 `jthread` 使用官方 `-fexperimental-library`，链接同 NDK 实验运行库。
- `liboreach_media_client.so`、`liboreach_android_media.so`、该 NDK 唯一的 `libc++_shared.so`。
- `host-abi-smoke`、`protocol-abi`、测试 JNI 和真实 FFmpeg 生成的 H.264/Opus 客户端测试输入。

包内保留 prefix、对应源码/补丁/许可、host link map、CMakeCache、compile_commands、构建命令及全部 DSO 的 DT_NEEDED/16KiB 审计。host/client 共享同一 libc++；协议 DSO 隐藏其静态 C++ 实现，不跨边界交换 C++ 对象。JDK21 在云端执行 AVC 封装测试。

`android-abi` 下载同次 x86_64 包，由 `android_stage.py` 校验后在 API34 AVD 执行真实 host/protocol ABI。`android-client` 额外使用 Rust1.100.1/cargo-ndk4.1.2 构建 engine、生成 UniFFI Kotlin，并用现有 tsnet Go1.27.1 固定模块图编译正式隧道库；SDK37/Build Tools37.0.0/CMake3.22.1 构建正式 debug 和 androidTest APK。APK 审计要求 engine、registry、tsnet、三类媒体库、唯一 libc++ 及测试 JNI/资源实际存在，并检查每个 ELF 和 zipalign。

App 的 Gradle/Java/Kotlin 源集由任务67提供；本目录只消费约定的 `androidApp/build/generated/{jniLibs,uniffi/kotlin,androidMediaTestJni,androidMediaTestAssets}`。客户端 instrumentation 执行任务55的生产 Surface/MediaCodec/AudioTrack 与输入映射用例，保存 PixelCopy、日志和计数；完整 MediaProjection/配对/系统声音/网络输入闭环仍按 host README 和主集成矩阵验收。

## 云端交互资源

真正云端 Windows 主机标签为 `[self-hosted, Windows, X64, oreach-cloud-media]`。需要登录用户的可捕获桌面（至少2560×1440）和真实默认音频输出/loopback。仓库变量 `OREACH_MEDIA_CLOUD_READY=true` 表示已配置资源，`OREACH_MEDIA_TESSERACT` 指向 Tesseract，再 dispatch `interactive=true`。

Windows hosted job 先把实际 SessionId、UserInteractive、屏幕、音频设备与服务状态写入 `build/media-hosted-session/windows-session.json`。资源存在只是会话诊断，最终仍需真实 Sunshine 配对、画面、OS 输入和音频结果。

交互入口连接任务52 host lifecycle/协议OS窗口及任务54 renderer/OCR输入回传。系统播放随机频率测试音，检查实际 Opus 解码样本能量/频谱和 SDL 消费；静音不能通过。公开证据只收白名单结果、截图、实际音频样本和脱敏日志。
