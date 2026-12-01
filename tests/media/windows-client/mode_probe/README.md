# Moonlight 目标配置云端验证

本目录验证固定 Moonlight 的真实 `FFmpegVideoDecoder(false)` → renderer → `Pacer::initialize(window, frameRate, ...)` → 自有 bridge 空队列等待及完整回收。目标为 H.264/8-bit/SDR 1280×720 的30/60/90/120/144。没有向pull队列送入视频；上游初始化仍解码固定720p60测试样本，诊断明确记录 `sample_fps=60` 与 `fps_consumer=Pacer::initialize`。配置接受不等于持续FPS吞吐。

`mode_probe_validation`复用生产目标的全部源、编译定义、包含路径和链接依赖，独立编译为EXE以访问私有C++接缝；不增加DLL导出。它通过正式C ABI查询能力、创建实际owner和AUTO decoder，检查：

- 真实bridge等待、wake、stop和join，已有bridge时探测拒绝。
- 五条目标tuple的实际初始化、pull就绪及cleanup；32种候选结果使用生产C++投影函数验证缺档截断。
- 长度/读取复用同快照；活动owner重复读取不新建probe、不改变SDL、bridge、窗口或全局设置。
- SDL dummy窗口缺少Win32 WM信息，使原AUTO renderer真实初始化失败，检查每个候选完整回收；无效SDL驱动另验证子系统初始化失败会用空能力替换旧成功，恢复后重新成功。
- 桥、SDL子系统、日志和renderer hint释放/恢复；没有伪造接收、解码或呈现帧。

仅在真正GitHub Windows runner执行。正式构建入口仍为上级`run_cloud.py --build-only`，或正式native构建启用`OREACH_WINDOWS_MEDIA_TESTS=ON`；新增目标不会在CMake配置/构建时运行。父集成显式执行：

```text
python -B tests/media/windows-client/run_cloud.py --build <build> --prefix <固定依赖> --build-only
python -B tests/media/windows-client/mode_probe/run_cloud.py --binary "<build>/中文 空格媒体验证/mode_probe_validation.exe" --output <evidence>/mode-probe --require-software
```

`--require-software`适用于无硬解云机，要求两轮全部候选真实配置成功、backend=SDL且hardware=false。GPU环境省略该参数，按实际结果检查连续包络。runner保存完整日志、二进制/manifest/log SHA256、GITHUB_SHA/run/attempt与场景摘要；180秒超时或任一断言失败不会写成功摘要。父集成应将验证目录加入现有产物收集，核对同一候选生产DLL；已有`abi_loader`会从生产DLL触发同样诊断。不能拿独立EXE替代真实DLL和正式应用回归。

只读本地检查：`python -B tests/media/windows-client/test_mode_probe.py`、`check_mode_probe.py`。生产DLL日志用`check_mode_probe.py --log <log> --require-config --require-software`，GPU环境去掉require-software。日志验证器默认兼容368旧`auto-sample-v1`，旧来源始终只允许30；require-config明确拒绝旧版日志。新`auto-config-v2`只接受单条1280×720、8-bit、SDR及连续已接受候选的有限上限。缺档、未就绪、未回收、输出变化均不得扩大包络。

父集成另需运行`WindowsStreamConfigurationTest`全部26项（含原21项）、原renderer/reorder/首帧/stop回归、正式应用AUTO软件回退。当前基线`tests/media/windows-host/test_stream_config.py`中两项旧来源断言要求testOnly/固定30且禁止ConfigureAccepted，应由其owner更新为新版本合同；本目录不改host或workflow。持续120FPS仍按350报告的同session网络链、真实设备和两轮固定观测窗口验收。
