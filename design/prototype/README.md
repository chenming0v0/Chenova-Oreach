# MoFo Remote · miuix 高保真原型

按 app 真实页面（`app/shared/src/commonMain`）与 miuix 0.9.4 设计 token 制作的双端可交互原型，
用于在 M2 联调前确认产品视觉与信息架构。不参与构建，纯静态文件。

包含「线路选择」磨砂面板：公益线路 / 自建线路 / Tailscale / 局域网直连，按延迟与可用性分组，
可点击切换并回写设备卡片与连接页。

## 视觉基准

- 主色 `#3482FF`、错误色 `#E94634`（miuix `lightColorScheme` 默认值）
- 卡片圆角 16dp、按钮圆角 16dp、最小高度 40dp（`CardDefaults` / `ButtonDefaults`）
- 字号：主文 17 / 正文 16 / 辅助 13 / 脚注 11（miuix `TextStyles`）
- 背景：`#F2F3F5` + 蓝紫柔和渐变光晕；卡片：半透明白 + `backdrop-filter` 磨砂 + 细描边
- 线路面板：底部抽屉（Android）/ 居中浮层（Windows），延迟徽章按 绿/黄/灰 分级

## 文件

| 文件 | 说明 |
|---|---|
| `index.html` | 单文件可交互原型（Android 手机壳 + Windows 桌面窗口） |
| `screenshots/android-*.png` | Android 六屏预览（460×980，含手机边框） |
| `screenshots/windows-*.png` | Windows 六屏预览（1280×832，含窗口边框） |

## 打开方式

直接双击 `index.html`，或用任意静态服务器。支持查询参数：

```
index.html?platform=android&screen=home
index.html?platform=windows&screen=servers
```

- `platform`：`android` / `windows`
- `screen`：`home` / `connect` / `servers` / `settings` / `tofu` / `routes`
- `embed=1`：隐藏底部平台切换器（截图用）

页面内可点击底部导航 / 侧边导航、设备卡片「连接」、连接页返回等完成交互。

## 页面与真实 app 的对应

| 原型页面 | 真实实现 |
|---|---|
| 设备（被控端开关 + 已配对设备） | `ui/page/HomePage.kt` |
| 连接（状态机 + 会话信息） | `ui/page/ConnectionPage.kt` |
| 服务器（公益 + 自建 + TOFU） | `ui/page/ServersPage.kt` |
| 设置（设备名 / 指纹 / 密钥导入） | `ui/page/SettingsPage.kt` |
| 底部导航 / 侧边导航 | `ui/MainScaffold.kt`（窄屏 NavigationBar、宽屏 NavigationRail） |
| 线路选择（公益/自建/Tailscale/局域网 + 延迟） | `ui/component/RoutePickerSheet.kt` + `ui/model/RouteModels.kt` |

## 截图

### Android

| 设备 | 连接 | 服务器 |
|---|---|---|
| ![](screenshots/android-home.png) | ![](screenshots/android-connect.png) | ![](screenshots/android-servers.png) |

| 设置 | TOFU 指纹确认 |
|---|---|
| ![](screenshots/android-settings.png) | ![](screenshots/android-tofu.png) |

| 线路选择（磨砂面板） |
|---|
| ![](screenshots/android-routes.png) |

### Windows

| 设备 | 连接 | 服务器 |
|---|---|---|
| ![](screenshots/windows-home.png) | ![](screenshots/windows-connect.png) | ![](screenshots/windows-servers.png) |

| 设置 | TOFU 指纹确认 |
|---|---|
| ![](screenshots/windows-settings.png) | ![](screenshots/windows-tofu.png) |

| 线路选择（磨砂浮层） |
|---|
| ![](screenshots/windows-routes.png) |

## 说明

- 原型展示浅色主题；真实 app 跟随系统深浅色（`ThemeController(ColorSchemeMode.System)`）。
- 页面数据为演示数据（设备名、指纹、延迟），结构字段与 `StateModels.kt` 一致。
- Windows 版按宽屏 `NavigationRail` 布局设计；Android 版按窄屏 `NavigationBar` 布局。
