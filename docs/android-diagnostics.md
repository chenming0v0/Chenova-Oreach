# Android 诊断日志

1. 进入“我的 → 设置”，开启“记录诊断日志”。开关在重启后保留。
2. 按实际使用路径连接远端并复现退出、断流或输入异常。
3. 返回设置，点击“导出诊断日志”，保存 `Chenova-Oreach-logs-时间.zip`。
4. 发送完整 ZIP，并注明异常时间、是否主动退出，以及帧率和码率设置。

ZIP 中的 `README.txt` 说明各文件用途：

- `remote-session.log`、`remote-session-previous.log`：远控连接、媒体错误、保活状态和停止原因。
- `events.log`、`events-previous.log`：系统日志、Activity 生命周期和 Tailscale 登录过程。
- `device.txt`：设备、版本与构建信息。
- `previous-exit.trace`：系统提供的上次进程退出记录，存在时导出。

两组日志各自轮转，各保留当前和上一份约 2 MiB 文件；系统 trace 最多 512 KiB。关闭记录后，已有日志仍可导出。日志保存在应用私有目录，导出位置由用户选择。文本会隐藏 URL、Tailscale Auth Key 和常见凭据；媒体诊断只记录固定状态、错误码与数值，不记录键盘、触摸或文本输入内容。

## 远控退出定位

按同一时间段对照两组日志。`events.log` 中的音频停止和 Surface 移除表示媒体收尾，具体原因查看远控日志：

- `remote.stop_requested`：控件或通知栏主动退出。
- `remote.media.stop`：首次平台停止来源、媒体编号、代次、呈现帧数和持续时间。
- `remote.media.request_failed`：失败操作、错误码、阶段、上游错误码；输入仅记录批次数量。
- `remote.media.event`：引擎事件序号、错误阶段及关闭原因；按序号保留错误与后续清理的先后关系。
- `remote.media.snapshot`：状态或错误变化。
- `remote.media.statistics`：每五秒及停止时记录接收、解码、呈现、音频、丢包和队列统计。
- `remote.tailnet.health` 记录保活、身份复核和本次会话两个方向的视频转发计数。电脑被控时，对照 Windows 的 `video_local_rx`（接收本地宿主包）、`video_ts_tx`（成功交给 TS）和 Android 的 `video_ts_rx`（从 TS 收到有效包）、`video_local_tx`（成功交给本地播放器端口）。`video_tx_*` 与 `video_rx_*` 分别记录向 TS 和向本地转发时的 `full`（队列满）、`expired`（超时）及 `send_dropped`（无目的端或投递失败丢包）。各值按本次授权累计。

Tailnet 诊断的 `end_reason` 区分 `identity_refresh_timeout`（复核有效期耗尽）、`identity_refresh_failed`（明确复核失败）、`heartbeat_receive_timeout`、`heartbeat_ack_timeout`、`heartbeat_send_failed`、`heartbeat_invalid`、`control_send_failed` 和 `control_receive_failed`。身份快照单次查询超时会在原有三秒有效期内重试；失败不延长有效期，明确身份变更立即撤销。

Android 11 及以上会在下次启动补取系统退出原因；原生崩溃 trace 可能是 tombstone protobuf。`tailscale.snapshot` 的 `loggedIn=true` 只表示登录状态，连接是否健康需结合远控日志。

`remote.tailnet.health` 的 `video_ts_receive_buffer_bytes` 是本次视频 socket 的实际 TS 用户态缓冲，`video_ts_receive_dropped` 是该 socket 在应用转发队列之前发生的累计接收溢出，跨流切换沿用同一 socket。协议接收统计每秒独立刷新，不依赖解码出完整帧；`oreach-moonlight video_recovery` 记录视频包继续到达但完整帧停顿时补发的关键帧请求，最多每两秒一次。
