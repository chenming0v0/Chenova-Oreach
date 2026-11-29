# mofo-sunshine-host

Sunshine 便携宿主管家（AGPL-3.0-or-later）。

## 目录约定

便携目录（含 `sunshine.exe`、`assets/`、`tools/`）由
`scripts/fetch-sunshine.ps1` 从官方 Windows MSI 解包生成到
`app/desktopApp/resources/common/sunshine`（jpackage 的 `appResourcesRootDir` 只收集
`common/`、`windows/` 等平台子目录），CI 在打包 MSI 前自动执行。

运行时由 desktopApp 通过 jpackage 资源目录提供：

```text
System.getProperty("compose.application.resources.dir") + "/sunshine"
```

## 能力

- `SunshineHost::ensure_layout`：校验便携目录完整性；
- `set_credentials`：调用 `sunshine.exe --creds` 设置 Web 管理账号；
- `write_config`：合并写入 `config/sunshine.conf`（port/address/file_state）；
- `start` / `stop` / `status`：进程生命周期与 Web 端口探测；
- `pending_pairings` / `approve_pairing`：通过 `/api/pin` 读取与批准配对（HTTPS + Basic Auth）。

## 说明

- Sunshine 本体为 GPLv3，独立进程分发与调用，不修改源码；
- Windows 捕获/编码依赖 Sunshine 自身服务，首次使用可能触发管理员授权；
- M2 阶段由客户端生成 PIN 并通过自有通道发给宿主，宿主 UI 调用 `approve_pairing` 自动批准。
