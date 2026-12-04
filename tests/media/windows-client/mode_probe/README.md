# Moonlight 目标配置云端验证

本目录验证固定 Moonlight 的真实 `FFmpegVideoDecoder(false)` → renderer → `Pacer::initialize(window, frameRate, ...)` → 自有 bridge 空队列等待及完整回收。目标为 H.264/8-bit/SDR 1280×720 的30/60/90/120/144。上游初始化解码固定720p60测试样本，诊断记录 `sample_fps=60`、`fps_consumer=Pacer::initialize` 和 `throughput_measured=false`；持续FPS吞吐通过真实流另行验收。

`mode_probe_validation.exe` 复用生产目标的全部源、编译定义、包含路径和链接依赖，独立编译以访问私有C++接缝。它通过正式C ABI查询能力、创建实际owner和AUTO decoder，检查：

- 真实bridge等待、wake、stop和join，已有bridge时探测拒绝。
- 五条完整tuple的实际初始化、pull就绪及cleanup；32种候选结果通过生产C++投影函数验证缺档截断。
- 长度/读取复用快照；活动owner重复读取不新建probe，不改变SDL、bridge、窗口或全局设置。
- SDL dummy窗口造成原AUTO renderer真实初始化失败，各候选完整回收；无效SDL驱动另验证初始化失败替换旧成功，恢复后重新配置。
- bridge、SDL、日志和renderer hint释放/恢复，无输入帧的配置验证保持帧计数为零。

## 正式 producer 与 hosted 执行

现有 `media-control2.yml` 的 `windows-native` job 调用 `scripts/media/windows_clients.py`，经 `scripts/media/windows/CMakeLists.txt` 开启 `OREACH_WINDOWS_MEDIA_TESTS=ON`，同时构建生产DLL及独立验证器。验证器列为必需暂存文件，并随真实PE依赖、file-manifest和SHA256SUMS进入 `media-release-clients-complete.zip`。缺少验证器会使producer失败。

同一job调用 `scripts/media/cloud_checks.py --bundle build/media-release-clients --output build/media-hosted-evidence`。入口先核实际checkout、producer source/run/attempt/repository/lock、固定Moonlight来源manifest及全部native文件hash，再在中文空格目录隔离PATH执行：

1. 原protocol ABI检查。
2. `abi_loader.exe` 加载同包生产 `oreach_windows_media.dll`，180秒超时；用 `check_mode_probe.py --require-config --require-software` 验证真实DLL诊断。
3. 独立 `mode_probe/run_cloud.py` 执行验证器并复核JSON与原日志。即使DLL配置失败仍收集独立场景诊断；任何一项失败都不能通过hosted检查。
4. 原两轮renderer、首帧、静音/音量、B-frame reorder、同sink隐藏恢复和stop门槛继续由原入口验收。

仅在真正GitHub Windows runner中，以下命令可定向重跑同源producer的独立场景：

```text
python -B tests/media/windows-client/mode_probe/run_cloud.py --bundle build/media-release-clients --binary build/media-release-clients/native/mode_probe_validation.exe --output build/media-mode-probe-evidence --require-software
```

`--require-software` 要求初次与恢复两轮全部候选配置成功、实际backend=SDL且hardware=false。GPU环境省略该参数，按实际backend记录；AUTO请求不能直接计为硬解。独立构建入口 `../run_cloud.py --build-only` 仍可编译和暂存验证器，正式来源验收使用上述producer包。

成功或失败均保存 `mode-probe.json` 与 `mode-probe.log`。JSON包含状态、明确失败原因、producer身份、验证器/生产DLL/依赖/manifest/log的SHA256；180秒超时会终止进程并记录failed。C++逐条刷新日志，保留阻塞前的真实诊断。标准入口的文件位于 `build/media-hosted-evidence/mode-probe/`，由既有always封存与 `media-hosted-evidence-<run>-<attempt>` 产物收集。父集成核验同一SHA/run/attempt的producer包及hosted证据，独立EXE通过不能替代生产DLL。

## 本机静态与mock回归

```text
python -B tests/media/windows-client/test_mode_probe.py
python -B tests/media/windows-host/test_stream_config.py
python -B tests/media/windows-client/mode_probe/test_cloud.py --work <scratch>
python -B tests/media/windows-client/mode_probe/test_delivery.py --work <scratch>
```

这些用例只读取文件、生成不可执行mock文件或替换子进程调用。覆盖真实暂存/归档函数、依赖递归、hosted编排、来源/hash失配、缺文件、缺日志、旧来源、未pull/cleanup、子进程失败/超时与失败诊断。平台清单要求完整desktop80项、配置类26项；每个新增方法缺失、skip或失败均拒绝。唯一原双机条件用例按既有环境规则单列。

生产DLL日志检查默认兼容旧 `auto-sample-v1`，旧来源始终只允许30；`--require-config`明确拒绝旧来源。新 `auto-config-v2` 只接受单条1280×720、8-bit、SDR及连续前缀上限。host仍使用可信offer及自己的连续前缀，客户端配置证据不能越过host限制。

父集成执行真正C++构建、`:desktopApp:test`与26项必需配置测试验收，继续正式应用AUTO、首帧、输入、音量及两轮stop/reconnect回归。持续120/144FPS仍需350报告第10节的同session网络链、真实设备及两轮固定窗口证据。
