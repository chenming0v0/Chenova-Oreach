# 原型公共素材与图标

基准是用户指定的 `MoFo-Remote(3)` 高保真原型（2026-12-01）。用户明确要求在本项目原样使用其素材；这里保留文件内容、来源名称和 SHA256，不重新绘图。原型没有提供独立的素材许可证文本；本记录不另行声明第三方图标库许可或公有领域身份。转换器、组件和测试代码使用仓库的 AGPL-3.0-only 许可。

`manifest.json` 登记四个 PNG 和三个源文件快照。三张主图片在原型 `js/data.js` 的 `MF.IMG` 中命名；Android 遮罩来自 `css/tokens.css` 的 `mask`。`icons.js` 自述图标为原型自绘，其中 `srv` 来自用户提供的服务器图形。

| 原始文件 | Compose drawable | 用途 |
| --- | --- | --- |
| task-mx1ein9d4g31c-04.png | prototype_portrait.png | 手机默认画面、手机空态 |
| 1795940967_f90e9d9a63530dd32ee08c7b.png | prototype_landscape.png | 电脑默认画面、桌面空态、线路背景 |
| task-mx1kxrmmjf0eq.png | prototype_avatar.png | 已有身份的透明猫猫头像 |
| android-white.png | prototype_android_mask.png | 128×128 的 Android 遮罩，居中 80%，随 tint 着色 |

图片均逐字节复制到 `app/src/commonMain/composeResources/drawable/`。设备 `shot` 分支在原型本身是 CSS 示例桌面，保留现有示意桌面接口；真实媒体画面应由会话页面提供。

## 精确图标转换

`python -B scripts/ui/prototype_glyphs.py` 检查生成代码是否同步；显式 `--write` 才更新 `PrototypeGlyphData.kt`。转换器以原型快照为唯一输入，静态读取 72 个字符串，展开 `srv` 的十个子轮廓；没有执行 JS。运行时 73 个图标只包含真正的 pathData，共 134 个元素。圆角矩形按 SVG 半径截断规则使用四段椭圆弧，圆使用两段圆弧；每个元素分别保留 fill/stroke、nonzero/evenodd 和原型变换次序。图标画布固定 24×24，描边端点/连接为 round；Android 使用额外的位图遮罩。

`Glyph`、`PhoneIcon`、`DIcon` 原接口均委托 `PrototypeGlyph`。没有引入近似图标库或升级 Miuix。

`python -B scripts/ui/test_prototype_assets.py` 执行静态回归。`PrototypeAssetsTest` 的六项 Kotlin 测试要在云端执行，包含 73×3 次 ImageVector 实际构造以及混合填充、服务器变换、主题和滤镜验证。

## 图片裁切与页面接法

`PrototypeArtwork(portrait, modifier, positionY, dim)` 使用 `ContentScale.Crop`；纵向百分比通过 `BiasAlignment(0, positionY*2-1)` 作用于裁切溢出量。`PrototypeCrop` 定义：缩略图/头像 .30，空态 .36，手机详情 .38，桌面详情 .58，线路 .62。

`CatAvatar`/`DCatAvatar` 已接原图、150° 渐变底色和外圈。`LandscapeThumb`/`PortraitThumb`/`DeviceThumb` 新增尾部可选 `positionY`，默认缩略图 .30；`DArt` 默认桌面详情 .58。页面所属组继续接：

- 手机 `PhoneDevicesPage` 空态传 `PrototypeCrop.empty`；`PhoneDevicePage` 详情的 `DeviceThumb` 传 `PrototypeCrop.phoneDetail`。
- 桌面 `DesktopDevicesPage` 空态的 `DArt` 传 `PrototypeCrop.empty`。
- 桌面 `DesktopServersPage` 把自绘背景 Canvas 换为 `PrototypeRouteBackground(line?.src ?: "none", Modifier.fillMaxSize())`。手机现有 `ConstructivistBackground` 已委托该实现。

线路背景使用原图的 120% 盒子、50%/62% 裁切、24 秒平移缩放和来源色调；玻璃区域从 top=50dp 到 bottom=12dp。模糊只应用在玻璃区内重绘的背景图，正文由页面另层绘制。低能力端可设 `blurEnabled=false`，继续使用现有半透明玻璃底色。Compose 在不支持 blur 的 Android 版本会忽略该效果；必须在云端截图确认降级可读性与叠层一致性。

## 主题与单宿主

`ui.theme.OreachTheme` 将现有颜色和字号 token 映射到 Miuix 0.9.4 的 `Colors`/`TextStyles`。默认通过 `OreachPopupHost` 使用官方 `Scaffold`，由它创建独立窗口的弹层状态及唯一 `MiuixPopupHost`；没有手动再插入宿主。嵌套 `OreachTheme` 由 CompositionLocal 避免重复宿主。调用者若已经自带 Miuix `Scaffold`，使用 `OreachTheme(dark, popupHost=false)`。

旧 `App.kt` 使用的是另一个包内的 `ui.OreachTheme` 和它自己的 Scaffold，不受此处包装影响。系统安全区仍由页面 shell 处理，公共宿主为零 inset。纯 Box 弹窗保持原型外观，未换成不同造型的库弹窗。

字体继续使用平台 SansSerif 回退，原型 MiSans/HarmonyOS/微软雅黑字体栈的字形与实际行高仍须云端逐平台核对。

## 动效接法

`OreachMotion` 的 spring/bounce 采样逐点对应 `motion.css` 的 CSS linear()；保留旧 sink/rise/fastMs/baseMs/slowMs 调用，补充 page=620ms/36ms 错峰、detail=600ms/28ms、弹层620ms/500ms、遮罩300ms、离场240ms、按下120ms/松开550ms。

- 页面子项使用 `Modifier.prototypeEnter(index, PrototypeEnter.Page, navigationKey)`；列表用 `ListItem`（0/60/110/160/200ms），详情用 Push/Back，弹窗项用 DialogItem（0..150ms），普通菜单用 Popup（右上角缩放）。同页重组保留 navigationKey，避免重复播放。
- `Pressable`、PhoneIconButton、桌面三种按钮和 DIconButton 已接按压；普通 .sink/.mini-btn=.93，主按钮=.96，图标按钮=.86。两个平台开关统一到 `PrototypeSwitch`，保留 50×30/22dp 几何，按住后滑块变宽28dp。
- `PrototypeModal(visible, onDismiss, onHidden, wide, desktop)` 在 `visible=false` 后保留到离场完成。页面宿主先改 visible，在 onHidden 才 pop；默认移动端底部18dp，desktop=true 使用24dp四边与居中缩放。
- 原 `PhoneDialog` API 保留，遮罩关闭已经延迟到动画结束。按钮直接调用页面 state.pop 的路径，需要页面组改为宿主 visible/onHidden 协作；直接从组合中移除无法播放退出动画。
- `LocalPrototypeMotion` 可由外层提供 `PrototypeMotionSettings(reduced, decorations)`。动态背景关闭时图片保持 CSS 未动画的120%底图；减少动态时停止背景循环并缩短公共动画。

## 云端图集与资源打包

`PrototypeGlyphGallery(names=...)` 是云端验收入口。按图标名称可分批截图；每行三列依次调用 Glyph、PhoneIcon、DIcon，每列显示14/24/40dp。深浅主题各跑一次，并单独检查 srv 镂空、play 不填充、pip/sliders 混合填充、Android 遮罩。

公共模块已增加 `compose.components.resources`、`androidResources.enable=true` 和固定资源包 `io.github.chenming0v0.oreach.resources`。当前 Wasm 预览通过共享源目录接入，预览所属组需同时加入此资源依赖及同包名，并配置：

```kotlin
compose.resources {
    packageOfResClass = "io.github.chenming0v0.oreach.resources"
    customDirectory(
        sourceSetName = "commonMain",
        directoryProvider = provider { layout.projectDirectory.dir("../Chenova-Oreach/app/src/commonMain/composeResources") },
    )
}
```

目录应按云端实际 checkout 布局调整；本 UI 工作树未修改预览工程。云端需验证 Android APK、Desktop 分发和 Wasm 资源可加载、弹窗高度/进出动画、线路背景与文字分层截图。静态检查通过不替代这些构建/渲染证据。
