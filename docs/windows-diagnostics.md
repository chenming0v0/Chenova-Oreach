# Windows 断线诊断

Beta 3.5 Windows 便携诊断包默认记录远控退出路径，手机使用 Beta 3.4 即可配合复现。

1. 关闭旧版 Windows 程序，将新包解压到新目录，启动 `ChenovaOreachControl2.exe`。
2. 按原来的帧率、码率连接并复现退出。
3. 双击便携包内的 `Export-Diagnostics.cmd`，收集到的 ZIP 保存在桌面。
4. 同时发送电脑 ZIP、手机完整诊断 ZIP，并注明异常时间。

默认目录为 `%LOCALAPPDATA%\Chenova\Oreach-Control2\diagnostics`。使用 `--data-dir` 时，日志位于指定数据目录下的 `diagnostics`。

- `engine.log`：首次媒体停止原因、此前阶段、错误阶段、上游错误码及帧数。
- `tailnet.log`：每五秒保活状态和首次终止原因。授权终态直接落盘，不依赖界面轮询。
- `host.log`：宿主输出分类、进程启动/退出、退出码、停止/强制终止以及健康检查来源。

三类日志各保留当前和上一份，每份约 2 MiB，总占用约 12 MiB。`unix_ms` 是 Unix 毫秒，可与手机日志时间对齐；`pid` 为当前应用进程，`host_pid` 为本次 Sunshine 进程。宿主健康检查的 `source` 区分授权、进程、桌面、显示、采集或流状态。停止前保留采集失败标志、模式失败原因和断连计数。

宿主原始临时文件仍随收尾清理；诊断白名单中的宿主事件已经写入独立日志，清理和重新连接不会删除它们。日志不保存输入正文、配对 PIN、证书、密钥或请求原文。日志写入失败不改变会话结果。

发行包复用 Beta 3.2 的 Windows 启动器、JVM 和平台媒体组件，替换本次源码编译的 `oreach_engine.dll`。`diagnostic-build.json` 记录实际引擎源码与版本；已有桌面界面的基础版本显示保持不变。
