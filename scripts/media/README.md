# 云端媒体构建与验收

所有编译和媒体联调都在 GitHub Actions 托管运行器上执行。

## 入口

- `media-control.yml` 可手动运行，构建 Windows 原生客户端、Windows 主机工具与 Android 双 ABI 原生库，使用临时 Onexus 和两台模拟器进行 Android 连接测试。
- `media-source-control.yml` 由上述工作流调用，生成源码与许可证包、Windows Sunshine 原生包，并测量 Opus 和 ENet 的实际包长。
- 正式客户端与安装器由 `build.yml` 构建。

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


Windows 许可采集由 `windows_licenses.py` 直接读取已验签 binary/source 归档，并再次核对归档 SHA256 与 `.PKGINFO` 的包名、版本、pkgbase、许可声明。按真实包成员采集 `share/licenses` 以及 `share/doc`、`share/icu` 等目录的明确许可文件；完整保留 `spdx:` 表达式，不把表达式当文件路径。缺少安装许可时，优先复用同源码、同版本、同声明的拆分包，否则只取对应源码归档内顶层许可、Debian copyright 及经 PKGBUILD 核对的实际组件许可。Tcl 扩展按二进制实际安装内容选取，普通文档、测试和未使用组件不进入许可目录。

ca-certificates 的 MPL/版权声明取自其对应版本源码中的 `debian/copyright`；该文件引用的 GPL-2 及 LGPLv3 引用的 GPL-3，均从本次已验签依赖包的实际正文补齐。windows-default-manifest 20260815-1 只有原始 PKGBUILD 中的公有领域声明，按版本和配方 SHA256 精确审核，记录为 `public-domain-declaration`，同时完整源码检查要求实际 `genrc.py`。未知版本、空文件、缺少许可或引用正文均失败。

每条 `license_files` 保存输出路径/hash、`role`、来源归档类型/文件名/hash及嵌套成员路径；文件名使用稳定序号以适配 Windows 路径长度。重放必须逐项匹配这些记录，旧采集方式生成的 expanded lock 需重新云端采集审核。`tests/media/build/test_windows_licenses.py --work <新建临时目录>` 是独立纯文件 fixture 入口，也由现有 `test_foundation.py` 云端回归调用。真实包文件审计不能替代新 SHA 的云端验签和 Windows 构建。

`protocol-mtu` 使用固定依赖测量 Opus 与 ENet 包长。原生包随附依赖、许可证和对应源码。测试失败直接反映在对应作业中。

## Android 构建与运行链

`android-dependencies` 为 arm64-v8a/x86_64 各自使用 NDK 28.2.13676358/API24，编译以下真实产物：

- `liboreach_android_host.so`：固定 Sunshine 核心，10 个 C ABI 导出、隐藏静态依赖、`--no-undefined`、16KiB LOAD 对齐。NDK r28 的 `jthread` 使用官方 `-fexperimental-library`，链接同 NDK 实验运行库。
- `liboreach_media_client.so`、`liboreach_android_media.so`、该 NDK 唯一的 `libc++_shared.so`。
- `host-abi-smoke`、`protocol-abi`、测试 JNI 和真实 FFmpeg 生成的 H.264/Opus 客户端测试输入。

包内保留 prefix、对应源码/补丁/许可、host link map、CMakeCache、compile_commands、构建命令及全部 DSO 的 DT_NEEDED/16KiB 审计。host/client 共享同一 libc++；协议 DSO 隐藏其静态 C++ 实现，不跨边界交换 C++ 对象。JDK21 在云端执行 AVC 封装测试。

`android-client` 从同次构建获取 x86_64 原生包，使用 Rust 1.100.1、cargo-ndk 4.1.2 和 Go 1.27.4 生成引擎、绑定与隧道库。Gradle 构建 debug 和 androidTest APK。`android-host-pair` 使用这两个 APK 在两台 API 34 模拟器上验证采集、授权、输入、音量和画中画。

## Windows 交互测试

`interactive` 开启时，Windows 托管运行器复用本次原生包，运行双 JVM 串流、原生配对、音视频、输入与缓存重连。关闭时跳过 S1 运行包和两项交互作业。
