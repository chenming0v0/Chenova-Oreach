# 云端媒体构建与验收

所有构建、应用运行和媒体测试只在 GitHub Actions 执行。脚本拒绝本机 `hei1491` 作为 runner。工作目录必须新建，避免复用旧成功证据。

## 入口

- `media-source-control2.yml`：来源/许可/归档回归、固定来源与补丁、受控 Sunshine 构建、SAL 排除和 PE 依赖审计。可以独立 dispatch，也供媒体 workflow 调用。
- `media-control2.yml`：Windows UCRT64 固定客户端依赖与 DLL、C/Python ABI、两轮真实 renderer、MSVC Rust native_loading、Kotlin compileKotlin、双 ABI NDK 公共依赖与协议 DSO、可选云端交互验收。
- Windows 最终门禁要求交互 job 成功；未配置云端交互资源时写明待验并失败。静音 renderer 只计视频/生命周期回归，不能据此声明音频通过。

```bash
# 在GitHub UCRT64 shell
python -B scripts/media/build.py --target windows-x64 --profile release
python -B scripts/media/windows_clients.py
python -B scripts/media/cloud_checks.py --bundle build/media-release-clients --output build/media-hosted-evidence

# 在GitHub Linux，NDK由sdkmanager安装固定版本
python -B scripts/media/android_dependencies.py --abi arm64-v8a --ndk "$ANDROID_HOME/ndk/28.2.13676358" --work build/media-ndk-arm64-v8a --output build/media-release-arm64-v8a
```

`build.py --component native-clients` 可选择客户端构建；请用 `--work`/`--output` 指定与 Sunshine 不同的新目录。Android 的 `--component ndk-dependencies` 同时要求 `--ndk`。`application` 仍由主集成/安装器流程处理，明确返回待接线，不能产生空应用资产。

## 来源与重放

`third_party/media/upstreams.lock.json` 固定 34 个来源及 51/52 的补丁、工具 hash。Sunshine 在来源阶段调用受控 host 的 `apply_patch.py`，逐文件核对 before/after；实际工作树再次验证，构建后调用 `stage.py` 并补齐 PE 依赖。Moonlight 由 `prepare_sources.py` 生成独立 `prepared/protocol`，原始与修改后完整源码、账本和补丁同包。

Windows 客户端从锁定源码编译 OpenSSL/curl/Expat、SDL2/Opus、FFmpeg/x264。OpenSSL 和 curl 为静态、OpenSSL TLS 后端；SDL/Opus/FFmpeg 为随包 DLL。关闭 FFmpeg 自动探测，避免隐式引入未归档外部库。运行库从实际 PE imports 递归补齐，错误立即失败。pkg-config 前缀改为相对 `pcfiledir` 并记录变更 hash，以支持 MSYS、原生 CMake 和下载后重定位。

两个 Windows job 的 UCRT64 包集合不同，各自产生 `windows-expanded-lock.json`。首次为 `bootstrap-review-required`，只有实际下载、签名、源码实体、许可检查成功后输出；主代理审核后分别提交再传入 `clients_expanded_lock` 与 `sunshine_expanded_lock`。不会从报告手填来源 hash。`observed-packages.json` 只是失败诊断，不能作为已审核锁使用。

完整包提供 `BUILD-INFO.json`、`SHA256SUMS`、SPDX、许可、对应源码及构建参数/日志。原生包在测试前上传，状态是 `built/tests=pending`；实际测试结论在同次 run 的 evidence artifact。证据汇总通过完整源码 SHA、来源锁 hash、run_id/run_attempt 关联 `media-source-license` artifact。交互下载脚本核对完整实体集合、hash和同次 run，拒绝错版本输入。

## 云端交互资源

只使用真正云端 Windows 主机，标签 `[self-hosted, Windows, X64, oreach-cloud-media]`。必须在登录用户的可捕获桌面运行，桌面至少 2560×1440，具备真实默认音频输出/loopback；不能作为 Session0 服务运行。仓库变量 `OREACH_MEDIA_CLOUD_READY=true` 表示资源已经配置，`OREACH_MEDIA_TESSERACT` 指向预装 Tesseract 的绝对路径，再 dispatch `interactive=true`。

入口连接任务52 host lifecycle/真实协议OS窗口，以及任务54两轮真实呈现与OCR输入回传。系统播放随机频率测试音，观察真实收到的 Opus 解码采样并检验能量/频谱，同时要求 SDL 实际消费采样；零数据、静音或只收包不能通过。测试身份和私有配置留在独立私有目录，公开资产只收白名单结果、截图、实际音频样本和脱敏日志。

## Android owner接入

每个 `media-ndk-<ABI>` 完整包包含 `prefix`、`prepared/protocol`、`sources/opus`、`liboreach_media_client.so`、ELF审计、完整对应源码与许可。NDK 28.2.13676358/API24，ABI为arm64-v8a/x86_64；公共DSO按16KiB对齐，检查DT_NEEDED无遗漏，使用静态C++运行库并隐藏静态依赖符号。

任务55现有 `tests/media/android-client/cloud_build.py` 接收 `--opus-source <解包根>/sources/opus`，并在 `androidApp/build/generated/jniLibs/<ABI>/` 合并同ABI公共协议DSO；若后续改为预构建依赖，其CMake可从 `prefix` 查找 `Opus::opus`。任务55当前使用同NDK的 `libc++_shared.so`，公共协议DSO隐藏并静态链接自身C++实现，不共享C++对象；APK仍只能包含该NDK的一份共享运行库，禁止pickFirst掩盖冲突。任务56的 host 仍需 Sunshine Android 专用依赖/构建接线。本入口没有生成完整Android应用或声明平台/四方向E2E通过。
