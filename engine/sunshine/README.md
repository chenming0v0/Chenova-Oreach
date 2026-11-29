# mofo-sunshine-host（宿主核心管家）

AGPL-3.0-or-later。管理「MoFo 宿主核心」：基于 LizardByte/Sunshine 二改的无界面被控端核心。

## 运行形态

- 可执行文件：`mofo-host-core.exe`（上游 `sunshine.exe` 重命名）；
- 无系统托盘、无第三方 Web UI 前端（`assets/web` 已裁剪），仅保留本机 `127.0.0.1` 的内部 API；
- 状态与日志写入 `%LOCALAPPDATA%\MoFo\host-core\`；
- 由 MoFo 应用启动/停止，用户界面只显示「宿主核心」「配对码」，不出现第三方品牌。

## 打包

`scripts/fetch-sunshine.ps1` 从官方 Windows MSI 解包，重命名并裁剪后输出到
`app/desktopApp/resources/common/host-core`（jpackage 的 `appResourcesRootDir`）。
GPLv3 合规：随包保留 `LICENSE-Sunshine.txt` / `NOTICE-Sunshine.txt` 与 `HOST-CORE-SOURCE.md`。

## API

- `SunshineHost::ensure_layout`：校验宿主核心目录；
- `set_credentials`：写 Web 管理账号；
- `write_config`：写入 `127.0.0.1`、`system_tray=false`、`origin_web_ui_allowed=pc`、状态/日志路径；
- `start` / `stop` / `status`：隐藏窗口启动、进程树停止、状态探测；
- `pending_pairings` / `approve_pairing`：本机配对码读取与批准。
