# Windows 断线诊断

Windows 宿主记录远控会话的首次断线原因，以及已认证客户端重连时的握手结果。

同账号设备沿用自动连接，无需手动配对、输入 PIN 或二次批准。首次流媒体证书协商自动执行；已有身份验证成功后立即清除等待与超时计时器，等待期间仍处理停止和退出命令。

复现断线后，记下时间。在 Windows PowerShell 中运行仓库的 `scripts/export-windows-diagnostics.ps1` 可将默认目录的日志导出到桌面。使用自定义数据目录时，传入 `-Directory <诊断目录>`。

默认目录为 `%LOCALAPPDATA%\Chenova\Oreach-Control\diagnostics`。使用 `--data-dir` 时，日志位于指定数据目录下的 `diagnostics`。

- `engine.log`：首次媒体停止原因、此前阶段、错误阶段、上游错误码及帧数。
- `tailnet.log` 每五秒记录保活状态和 `health.video` 视频转发计数，并在授权结束时记录首次终止原因。电脑被控时，用 `video_local_rx` 和 `video_ts_tx` 对照手机的 `video_ts_rx` 和 `video_local_tx`。两个方向各自记录队列满、过期和投递丢包，字段见 [Android 诊断日志](android-diagnostics.md)。
- `host.log`：宿主输出分类、进程启动/退出、退出码、停止/强制终止以及健康检查来源。

`host.handshake_completed` 记录媒体会话标识、代次、握手结果以及 `method=session_certificate`。重连成功时会清除本轮等待，失败原因保存在宿主诊断中。

三类日志各保留当前和上一份，每份约 2 MiB，总占用约 12 MiB。`unix_ms` 是 Unix 毫秒，可与手机日志时间对齐；`pid` 为当前应用进程，`host_pid` 为本次 Sunshine 进程。宿主健康检查的 `source` 区分授权、进程、桌面、显示、采集或流状态。停止前保留采集失败标志、模式失败原因和断连计数。

宿主原始临时文件仍随收尾清理；诊断白名单中的宿主事件已经写入独立日志，清理和重新连接不会删除它们。日志不保存输入正文、配对 PIN、证书、密钥或请求原文。日志写入失败不改变会话结果。
