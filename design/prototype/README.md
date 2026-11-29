# MoFo Remote · miuix 高保真原型

按 app 真实页面（`app/shared/src/commonMain`）与 miuix 0.9.4 设计 token 制作的双端可交互原型，
用于在 M2 联调前确认产品视觉与信息架构。不参与构建，纯静态文件。

## 信息架构（对齐 UU 远程）

底部 / 侧边四个 Tab：**我的设备 / 远程协助 / 服务器 / 我的**。

- **我的设备**：在线 / 离线分组，设备卡片显示系统、指纹、当前线路与延迟；
- **远程协助**：设备指纹 + 6 位验证码发起远控；
- **服务器**：官方（CF）、自建（TUI）、Tailscale 三组，登录状态与延迟一目了然；
- **我的**：头像 + 主账号，默认显示优先级 **官方 > 自建 > Tailscale**，未登录显示「未登录」；
  自建服务器展示 TUI 名称、账号与密码掩码；可在「账号显示优先级」里手动指定。

线路选择面板：公益 / 自建 / Tailscale / 局域网直连，按延迟分级（绿/黄/灰），点击切换。

## 视觉基准

- 主色 `#3482FF`、辅助渐变 `#8A6BFF`；卡片圆角 16-20dp、按钮圆角 12-16dp
- 字号：标题 26 / 卡片主文 16 / 辅助 13 / 脚注 11（miuix `TextStyles`）
- 背景：蓝紫柔和渐变光晕；卡片：半透明白 + `backdrop-filter` 磨砂 + 细描边
- 延迟徽章：≤20ms 绿、≤60ms 黄、超时灰

## 文件

| 文件 | 说明 |
|---|---|
| `index.html` | 单文件可交互原型（Android 手机壳 + Windows 桌面窗口） |
| `screenshots/android-*.png` | Android 八屏预览（460×980，含手机边框） |
| `screenshots/windows-*.png` | Windows 八屏预览（1280×832，含窗口边框） |

## 打开方式

直接双击 `index.html`，或用任意静态服务器。支持查询参数：

```
index.html?platform=android&screen=devices
index.html?platform=windows&screen=profile
```

- `platform`：`android` / `windows`
- `screen`：`devices` / `assist` / `servers` / `profile` / `profile-loggedout` / `connect` / `routes` / `tofu`
- `embed=1`：隐藏平台切换器（截图用）

页面内可点击底部导航 / 侧边导航、设备卡片、线路项完成交互。

## 页面与真实 app 的对应

| 原型页面 | 真实实现 |
|---|---|
| 我的设备（在线/离线 + 被控开关） | `ui/page/DevicesPage.kt` |
| 远程协助（指纹 + 验证码） | `ui/page/RemoteAssistPage.kt` |
| 服务器（官方/自建/Tailscale + TOFU） | `ui/page/ServersPage.kt` |
| 我的（账号优先级 + 菜单） | `ui/page/ProfilePage.kt` |
| 连接（状态机 + 会话信息） | `ui/page/ConnectionPage.kt` |
| 设置（设备名 / 指纹 / 密钥导入） | `ui/page/SettingsPage.kt` |
| 四 Tab 导航 | `ui/MainScaffold.kt` + `ui/AppRoot.kt` |
| 线路选择 | `ui/component/RoutePickerSheet.kt` + `ui/model/RouteModels.kt` |
| 账号模型与优先级 | `ui/model/AccountModels.kt` |

## 截图

### Android

| 我的设备 | 远程协助 | 服务器 |
|---|---|---|
| ![](screenshots/android-devices.png) | ![](screenshots/android-assist.png) | ![](screenshots/android-servers.png) |

| 我的（已登录） | 我的（未登录） | 连接 |
|---|---|---|
| ![](screenshots/android-profile.png) | ![](screenshots/android-profile-loggedout.png) | ![](screenshots/android-connect.png) |

| 线路选择（磨砂面板） | TOFU 指纹确认 |
|---|---|
| ![](screenshots/android-routes.png) | ![](screenshots/android-tofu.png) |

### Windows

| 我的设备 | 远程协助 | 服务器 |
|---|---|---|
| ![](screenshots/windows-devices.png) | ![](screenshots/windows-assist.png) | ![](screenshots/windows-servers.png) |

| 我的（已登录） | 我的（未登录） | 连接 |
|---|---|---|
| ![](screenshots/windows-profile.png) | ![](screenshots/windows-profile-loggedout.png) | ![](screenshots/windows-connect.png) |

| 线路选择（磨砂浮层） | TOFU 指纹确认 |
|---|---|
| ![](screenshots/windows-routes.png) | ![](screenshots/windows-tofu.png) |

## 说明

- 原型展示浅色主题；真实 app 跟随系统深浅色（`ThemeController(ColorSchemeMode.System)`）。
- 页面数据为演示数据（设备名、指纹、延迟、账号），结构字段与 `StateModels.kt` / `AccountModels.kt` 一致。
- Windows 版按宽屏 `NavigationRail` 布局设计；Android 版按窄屏 `NavigationBar` 布局。
