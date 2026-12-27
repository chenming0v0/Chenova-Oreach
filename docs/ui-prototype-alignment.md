# 原型 UI 对齐基线 · 2026-12-13

## 方向与边界

本轮按用户最后确认的方向：**以 [MoFo-Remote(3)](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/index.html) 为视觉基准，修改本软件；原型不改。**

- 软件起点：`dev` / `3687164`；原型起点：`master` / `c691958`。
- 原型的评审面板、演示数据、模拟扫码计时器、假媒体桌面不进入生产逻辑。
- 同账号登录直连、账号＋设备验证码协助、主机保护、平台权限、真实串流配置继续保留；不恢复配对码或 PIN。
- 本轮未更改后端接口、CI、远控输入发送、媒体所有权及键位持久化契约。

## 后续修改的对应入口

下列原型文件为只读参考，不在软件仓库维护副本。修改原型后仍需同步对应的 Compose 实现；本轮没有建立自动代码生成或双向同步。

| 区域 | 原型基准 | 软件入口 |
| --- | --- | --- |
| 颜色、字体、圆角 | [tokens.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/tokens.css) | [OreachTheme.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/theme/OreachTheme.kt)、[DesktopTypography.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/DesktopTypography.kt) |
| 手机通用组件 | [components.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/components.css) | [PhoneComponents.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone/PhoneComponents.kt) |
| 手机页面和详情 | [pages.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/pages.js)、[page-device.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/page-device.js) | [phone](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone) |
| 桌面外壳及页面 | [desktop-shell.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/desktop-shell.js)、[desktop-pages.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/desktop-pages.js) | [desktop](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/desktop) |
| 登录、账号、服务器弹窗 | [modal-auth.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/modal-auth.js)、[modal-misc.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/modal-misc.js) | [手机业务弹窗](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone/business)、[桌面业务弹窗](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/desktop/business) |
| 扫码 | [scan.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/scan.css) | [ScanScreen.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/scan/ScanScreen.kt)、[ScanResultSheet.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/scan/ScanResultSheet.kt) |
| 远控、控制中心、键盘 | [remote.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/remote.css)、[phone-session.js](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/js/phone-session.js) | [session](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/session)、[DesktopRemoteWindow.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/desktop/DesktopRemoteWindow.kt) |
| 按键映射 | [keymap.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/keymap.css) | [keymap](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/keymap) |
| 首次引导和动效 | [guide.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/guide.css)、[motion.css](file:///C:/Users/HEI/Desktop/MoFo-Remote%283%29/css/motion.css) | [GuideOverlay.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/guide/GuideOverlay.kt)、[OreachMotion.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/theme/OreachMotion.kt) |

## 已验证

所有命令仅由主会话在本仓库主检出运行，使用已缓存依赖和 `--offline`。

- Windows / 共享 Kotlin：`:app:compileKotlinDesktop`、`:app:compileTestKotlinDesktop`、`:desktopApp:compileKotlin`、`:desktopApp:compileTestKotlin` 通过。
- Android：`:app:compileAndroidMain`、`:androidApp:compileDebugKotlin` 通过。
- 共享测试：118 项通过；Windows 字体选择：3 项通过；合计 **121 项，0 失败、0 跳过**。
- 新增 [PrototypeAlignmentRenderTest.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/desktopTest/kotlin/io/github/chenming0v0/oreach/ui/assets/PrototypeAlignmentRenderTest.kt)：实际 Compose 页面、登录弹窗、扫码、远控面板、键盘和键位编辑，深浅主题共 **78 张离屏图**，不创建可见窗口、不使用真实账户/远控连接。测试夹具只存在测试源码。
- 运行测试时通过任务临时初始化脚本设置 `java.awt.headless=true`；未修改 CI 或发行任务。
- [PhoneVideoOverlayTest.kt](file:///C:/Users/HEI/Desktop/MoFo-Remote%282%29/Chenova-Oreach/app/src/desktopTest/kotlin/io/github/chenming0v0/oreach/ui/session/PhoneVideoOverlayTest.kt) 将旧的 0–24 统计边距断言更新为原型规定的 26；媒体尺寸、工具栏、全屏和安全区偏移检查继续保留且通过。

## 验收限制与保留差异

> [!IMPORTANT]
> 以上证明源码可编译、测试覆盖的行为和离屏布局可运行，**不是逐像素相同的证明**；尚未做浏览器原型截图与软件截图的自动像素对比，也未跑 Android 真机/模拟器视觉验收。

- 字体优先级按原型选择本机已装字体；不安装字体。Android 使用系统回退，因此各平台字形/栅格化并不保证与浏览器完全一致。
- 玻璃模糊、阴影、弹簧和系统状态栏仍有 Compose/平台差异，待真机视觉复核。
- 原型旧设备 ID/六位码、固定 RTT、假任务视图、假输入法不会覆盖生产版本。
- 原型无真实数据接口的输入回显、双指缩放独立开关等未伪造实现；既有输入/缩放路径保持。
- 软件新增的主机保护、特权管理、诊断、注册/扫码登录、高级证书、Tailscale 管理、串流配置继续存在；其中手机串流配置从设备画面之前移至画面之后，保留自身的折叠、摘要和错误状态。
