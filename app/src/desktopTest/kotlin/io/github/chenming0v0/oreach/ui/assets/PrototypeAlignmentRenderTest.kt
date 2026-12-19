// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, androidx.compose.ui.text.ExperimentalTextApi::class)
package io.github.chenming0v0.oreach.ui.assets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.chenming0v0.oreach.ui.phone.*
import io.github.chenming0v0.oreach.ui.scan.*
import io.github.chenming0v0.oreach.ui.session.*
import io.github.chenming0v0.oreach.ui.keymap.*
import io.github.chenming0v0.oreach.ui.theme.*
import org.jetbrains.skia.Image
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 只在离屏 Skia 场景绘制，不创建 Window、启动运行时或访问真实账号/设备。 */
@RunWith(Parameterized::class)
class PrototypeAlignmentRenderTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "dark={0}")
        fun themes(): List<Array<Boolean>> = listOf(arrayOf(true), arrayOf(false))
    }

    private fun snapshot(signed: Boolean = true): UiSnapshot {
        val profile = ServerProfile("official", "官方服务器", "https://official.example", source = IdentitySource.Official)
        return UiSnapshot(
            nowMillis = 1_000_000,
            theme = if (dark) ThemeMode.Dark else ThemeMode.Light,
            account = AccountState(
                loaded = true, now = 1000,
                profiles = listOf(profile),
                identities = if (signed) listOf(LoginIdentity("official", IdentitySource.Official, "官方服务器", "界面检查", "render-account", 1)) else emptyList(),
                servers = if (signed) mapOf("official" to ServerSnapshot(
                    devicesSupported = true,
                    devices = listOf(
                        RemoteDevice("official", "render-pc", "工作电脑", "windows", true, true, Long.MAX_VALUE),
                        RemoteDevice("official", "render-phone", "安卓手机", "android", false, false, 0),
                    ),
                )) else emptyMap(),
            ),
        )
    }

    @Composable
    private fun Frame(content: @Composable () -> Unit) {
        val type = remember {
            val installed = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ENGLISH).toSet()
            val name = listOf("MiSans", "MiSans VF", "HarmonyOS Sans SC", "PingFang SC", "Microsoft YaHei UI", "Microsoft YaHei").firstOrNull { it in installed }
            OreachType(fontFamily = name?.let { FontFamily(it) } ?: FontFamily(Font("fonts/NotoSansSC-UI.ttf")))
        }
        CompositionLocalProvider(
            LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true, decorations = false),
            LocalOreachType provides type,
        ) { OreachTheme(dark = dark) { Box(Modifier.fillMaxSize()) { content() } } }
    }

    private fun ComposeUiTest.capture(name: String, width: Int, height: Int) {
        val bitmap = onAllNodes(isRoot()).onFirst().captureToImage()
        assertEquals(width, bitmap.width)
        assertEquals(height, bitmap.height)
        val destination = File("build/reports/prototype-alignment/${if (dark) "dark" else "light"}-$name.png")
        destination.parentFile.mkdirs()
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { destination.writeBytes(it.bytes) }
        }
        assertTrue(destination.length() > 0)
    }

    @Test fun desktopPagesAndDeviceDetailsRender() = runDesktopComposeUiTest(width = 1200, height = 760) {
        val model = DesktopModel().apply { applySnapshot(snapshot()) }
        setContent { Frame { DesktopApp(model, guideContent = {}) } }
        for ((name, view, title) in listOf(
            Triple("devices", DesktopView.All, "全部设备"),
            Triple("assist", DesktopView.Assist, "远控伙伴设备"),
            Triple("favorites", DesktopView.Favorites, "收藏设备"),
            Triple("servers", DesktopView.Servers, "默认线路"),
            Triple("settings", DesktopView.Settings, "设置"),
        )) {
            runOnIdle { model.view = view }
            onAllNodesWithText(title, substring = true).onFirst().assertExists()
            capture("desktop-$name", 1200, 760)
        }
        for (device in model.devices) {
            runOnIdle { model.view = DesktopView.Device(device.id) }
            onAllNodesWithText(device.name).onFirst().assertExists()
            capture("desktop-device-${device.os}", 1200, 760)
        }
    }

    @Test fun phonePagesAndDeviceDetailsRender() = runDesktopComposeUiTest(width = 368, height = 776) {
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            state = remember { PhoneUiState(scope).apply { applySnapshot(snapshot()) } }
            Frame { PhoneShell(state) }
        }
        for (tab in PhoneTab.entries) {
            runOnIdle { state.selectTab(tab) }
            onAllNodesWithText(tab.label).onFirst().assertExists()
            capture("phone-${tab.name.lowercase()}", 368, 776)
        }
        for (device in state.devices) {
            runOnIdle { state.openDevice(device.id); state.toastMessage?.let { state.dismissToast(it.id) } }
            onAllNodesWithText(device.name).onFirst().assertExists()
            capture("phone-device-${device.os.name.lowercase()}", 368, 776)
        }
    }

    private fun qualityActions(): UiActions {
        val preferences = PreconnectTestActions().apply { state.value = snapshot() }
        return object : UiActions by preferences {
            // 打开详情会触发设备发现，离屏场景只处理本地画质保存。
            override suspend fun dispatch(action: UiAction): UiResult = when (action) {
                is UiAction.Discover -> UiResult.Accepted()
                else -> preferences.dispatch(action)
            }
        }
    }

    @Test fun desktopDeviceQualityDialogsRender() = runDesktopComposeUiTest(width = 1200, height = 760) {
        val actions = qualityActions()
        lateinit var model: DesktopModel
        setContent {
            val scope = rememberCoroutineScope()
            model = remember { DesktopModel(scope, actions).apply { applySnapshot(actions.state.value) } }
            Frame { DesktopApp(model, guideContent = {}) }
        }
        for (device in model.devices) {
            runOnIdle { model.view = DesktopView.Device(device.id) }
            onNodeWithText("画质设置").performClick()
            onNodeWithText("${device.name} · 下次连接生效").assertExists()
            onNodeWithText("目标帧率").assertExists()
            onNodeWithText("自定义码率").assertExists()
            onNodeWithText("恢复默认").assertIsEnabled()
            capture("desktop-quality-${device.os}", 1200, 760)
            onNodeWithText("完成").performClick()
        }
    }

    @Test fun phoneDeviceQualityDialogsRender() = runDesktopComposeUiTest(width = 368, height = 776) {
        val actions = qualityActions()
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            state = remember { PhoneUiState(scope, actions).apply { applySnapshot(actions.state.value) } }
            Frame { PhoneShell(state) }
        }
        fun openQuality(os: DeviceOs) {
            val device = state.devices.single { it.os == os }
            runOnIdle { state.openDevice(device.id) }
            onNodeWithText("画质设置").performClick()
            onNodeWithText("${device.name} · 下次连接生效").assertExists()
            onNodeWithText("目标帧率").assertExists()
            onNodeWithText("自定义码率").assertExists()
            onNodeWithText("恢复默认").assertIsEnabled()
        }

        val originalQuality = onNodeWithText("原画\n30 Mbps")
        val highQuality = onNodeWithText("高清\n8 Mbps")
        openQuality(DeviceOs.Windows)
        highQuality.assertIsSelected()
        capture("phone-quality-windows", 368, 776)
        originalQuality.performClick().assertIsSelected()
        onNodeWithText("完成").performClick()

        openQuality(DeviceOs.Android)
        highQuality.assertIsSelected()
        originalQuality.assertIsNotSelected()
        capture("phone-quality-android", 368, 776)
        onNodeWithText("完成").performClick()

        openQuality(DeviceOs.Windows)
        originalQuality.assertIsSelected()
        capture("phone-quality-device-isolated", 368, 776)
        onNodeWithText("完成").performClick()
    }

    @Test fun wirelessDisplayPopoverShowsRefreshAndOtherDevicesGroup() = runDesktopComposeUiTest(width = 1200, height = 760) {
        val model = DesktopModel().apply { applySnapshot(snapshot()) }
        setContent { Frame { DesktopApp(model, guideContent = {}) } }
        onNodeWithContentDescription("无线副屏").performClick()
        onNodeWithText("可连接设备").assertExists()
        onNodeWithContentDescription("刷新设备").assertExists()
        onNodeWithText("其他设备").assertExists().performClick()
        assertEquals(1, onAllNodesWithText("安卓手机").fetchSemanticsNodes().size)
        onNodeWithText("其他设备").performClick()
        assertEquals(2, onAllNodesWithText("安卓手机").fetchSemanticsNodes().size)
        capture("desktop-wireless-display", 1200, 760)
    }

    @Test fun desktopHostSwitch() = verifyHostSwitch(false, 1200, 760)
    @Test fun phoneHostSwitch() = verifyHostSwitch(true, 368, 776)

    private fun verifyHostSwitch(phone: Boolean, width: Int, height: Int) = runDesktopComposeUiTest(width = width, height = height) {
        val base = snapshot()
        val profile = base.account.profiles.single()
        val control = ControlProfile(profile.id, profile.source, profile.url, "instance", "render-account", "local",
            true, 2000, 2000, 2000, 2000, emptyList())
        val ready = base.copy(account = base.account.copy(controls = mapOf(profile.id to control)),
            connection = ConnectionState(phase = LinkPhase.Idle, info = EngineInfo("v", "p", "local", "key", mapOf("direct_udp" to true))))
        val requests = mutableListOf<UiAction.IssueAssistCode>()
        val actions = object : UiActions {
            override val state = MutableStateFlow(ready)
            override suspend fun dispatch(action: UiAction): UiResult {
                if (action !is UiAction.IssueAssistCode) return UiResult.Unavailable("无此操作")
                requests += action
                val issued = if (action.disable) null else AssistCode("TEMP123456", 1500, "123456789", action.custom)
                return UiResult.Completed(if (issued == null) "已关闭协助" else "验证码已生成", assistCode = issued)
            }
        }
        val device = if (phone) "phone" else "desktop"
        setContent {
            val scope = rememberCoroutineScope()
            Frame {
                if (phone) {
                    val state = remember { PhoneUiState(scope, actions).apply {
                        applySnapshot(ready)
                        partnerId = "987654321"
                        selectTab(PhoneTab.Assist)
                    } }
                    PhoneShell(state)
                } else {
                    val model = remember { DesktopModel(scope, actions).apply {
                        applySnapshot(ready)
                        partnerId = "987654321"
                        view = DesktopView.Assist
                    } }
                    DesktopApp(model, guideContent = {})
                }
            }
        }
        val toggle = onNodeWithContentDescription("允许他人远程协助")
        toggle.performClick()
        toggle.assertIsOn()
        val id = onNodeWithContentDescription("复制设备 ID")
        val eye = onNodeWithContentDescription("显示设备验证码")
        val gear = onNodeWithContentDescription("刷新设置")
        val share = onNodeWithText("复制并分享")
        val mode = onNodeWithText("验证方式：仅使用临时验证码")
        val partner = onNodeWithText("远控伙伴设备")
        val controls = listOf(id, eye, gear, share, mode)
        val bounds = (controls + partner).map { it.fetchSemanticsNode().boundsInRoot }
        capture("$device-host-on", width, height)
        gear.performClick()
        onNodeWithText("立即刷新").assertIsDisplayed()
        capture("$device-host-refresh", width, height)
        onNodeWithText("立即刷新").performClick()
        mode.performClick()
        onNodeWithText("同时使用两种验证码").performClick()
        onNode(hasSetTextAction() and hasAnyAncestor(isPopup())).performTextInput("MixedCase42")
        onNodeWithText("保存").performClick()
        val both = onNodeWithText("验证方式：同时使用两种验证码")
        both.assertIsDisplayed()
        gear.performClick()
        onNodeWithText("立即刷新").performClick()
        assertEquals("MixedCase42", requests.last().custom)
        capture("$device-host-both", width, height)
        eye.performClick()
        onNodeWithText("TEMP123456").assertExists()
        toggle.performClick()
        toggle.assertIsOff().assertIsEnabled()
        onNodeWithText("TEMP123456").assertDoesNotExist()
        onNodeWithText("123 456 789").assertExists()
        val disabled = listOf(id, eye, gear, share, both)
        disabled.forEach { it.assertIsNotEnabled() }
        assertEquals(bounds.map { it.topLeft }, (disabled + partner).map { it.fetchSemanticsNode().boundsInRoot.topLeft })
        assertEquals(listOf(false, false, false, false, true), requests.map { it.disable })
        capture("$device-host-off", width, height)
        onNodeWithText(if (phone) "开始远控" else "连接").assertIsEnabled().performClick()
        onNodeWithText("输入设备验证码").assertExists()
    }

    @Test fun phoneMultiAccountAssist() = multiAccountAssist(true, 368, 776)
    @Test fun desktopMultiAccountAssist() = multiAccountAssist(false, 1200, 760)

    private fun multiAccountAssist(phone: Boolean, width: Int, height: Int) = runDesktopComposeUiTest(width = width, height = height) {
        val ready = multiAccountAssistSnapshot()
        val calls = mutableListOf<UiAction.Assist>()
        val actions = object : UiActions {
            override val state = MutableStateFlow(ready)
            override suspend fun dispatch(action: UiAction): UiResult {
                if (action !is UiAction.Assist) return UiResult.Unavailable("无此操作")
                calls += action
                return if (action.verifyOnly) UiResult.Completed("验证通过") else UiResult.Accepted()
            }
        }
        val platform = if (phone) "phone" else "desktop"
        lateinit var desktop: DesktopModel
        lateinit var mobile: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            Frame {
                if (phone) {
                    mobile = remember { PhoneUiState(scope, actions).apply { applySnapshot(ready); selectTab(PhoneTab.Assist) } }
                    PhoneShell(mobile)
                } else {
                    desktop = remember { DesktopModel(scope, actions).apply { applySnapshot(ready); view = DesktopView.Assist } }
                    DesktopApp(desktop, guideContent = {})
                }
            }
        }
        onNodeWithText("协助账号").assertDoesNotExist()
        onNodeWithText("user-home", substring = true).assertDoesNotExist()
        onNodeWithText(ready.localTailnetStatus()).assertDoesNotExist()
        onAllNodes(hasSetTextAction()).assertCountEquals(1)
        capture("$platform-multi-assist", width, height)
        for (entry in listOf("recent", "favorite", "manual")) {
            runOnIdle {
                if (phone) mobile.modals.clear() else {
                    desktop.modals.clear()
                    desktop.view = if (entry == "favorite") DesktopView.Favorites else DesktopView.Assist
                }
            }
            when {
                entry == "manual" -> {
                    onNode(hasSetTextAction()).performTextReplacement("345678901")
                    onNodeWithText(if (phone) "开始远控" else "连接").performClick()
                }
                phone -> {
                    onNodeWithText(if (entry == "recent") "最近连接" else "收藏设备").performClick()
                    onNodeWithText("987654321").performClick()
                }
                entry == "favorite" -> onNodeWithText("连接").performClick()
                else -> onNodeWithText("987654321").performClick()
            }
            onNodeWithText("设备 ID · 345 678 901").assertExists()
            onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Example42")
            onNodeWithText("验证").performClick()
            onNodeWithText("当前自建服务器").performClick()
            if (entry == "recent") capture("$platform-multi-route", width, height)
            onNode(hasText("连接") and hasAnyAncestor(isDialog())).performClick()
            waitForIdle()
        }
        assertEquals(6, calls.size)
        calls.chunked(2).forEach { pair ->
            assertEquals(listOf(true, false), pair.map { it.verifyOnly })
            assertEquals("home", pair.last().routeProfileId)
            pair.forEach { request ->
                assertEquals("345678901", request.assistId)
                assertEquals("home", request.profileId)
                assertEquals(ready.account.controls.getValue("home").assistOwner(), request.owner)
            }
        }
    }

    @Test fun desktopPartnerMenus() = runDesktopComposeUiTest(width = 1200, height = 760) {
        val model = DesktopModel().apply {
            applySnapshot(snapshot().copy(library = DeviceLibraryState(listOf(SavedDevice("123456789", "伙伴电脑", "official", true)))))
            view = DesktopView.Favorites
        }
        setContent { Frame { DesktopApp(model, guideContent = {}) } }
        onNodeWithContentDescription("更多操作").performClick()
        onNodeWithText("删除设备").assertIsDisplayed()
        capture("desktop-favorite-menu", 1200, 760)
        onNodeWithText("编辑").performClick()
        onNodeWithText("编辑收藏设备").assertIsDisplayed()
        capture("desktop-favorite-edit", 1200, 760)
        runOnIdle {
            model.modals.clear()
            model.openModal(io.github.chenming0v0.oreach.ui.desktop.AssistModal("123456789", stage = "route").apply { profileId = "official" })
        }
        onNodeWithText("临时 Tailscale").performClick()
        capture("desktop-assist-route", 1200, 760)
    }

    @Test fun phonePartnerMenus() = runDesktopComposeUiTest(width = 320, height = 568) {
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            state = remember { PhoneUiState(scope).apply {
                applySnapshot(snapshot().copy(library = DeviceLibraryState(listOf(SavedDevice("123456789", "伙伴电脑与较长备注", "official", true)))))
                push(PhoneModal.Favorites())
            } }
            Frame { PhoneShell(state) }
        }
        onNodeWithContentDescription("更多操作").performClick()
        onNodeWithText("删除设备").assertIsDisplayed()
        capture("phone-favorite-menu", 320, 568)
        onNodeWithText("编辑").performClick()
        onNodeWithText("保存修改").assertIsDisplayed()
        capture("phone-favorite-edit", 320, 568)
        runOnIdle {
            state.modals.clear()
            state.push(PhoneModal.Assist("123456789").apply { profileId = "official"; stage = "route" })
        }
        onNodeWithText("临时 Tailscale").performClick()
        capture("phone-assist-route", 320, 568)
    }

    @Test fun desktopLoginDialogsRender() = runDesktopComposeUiTest(width = 1200, height = 760) {
        val model = DesktopModel().apply { applySnapshot(snapshot(signed = false)) }
        setContent { Frame { DesktopApp(model, guideContent = {}) } }
        for ((name, modal) in listOf(
            "pick" to LoginPickModal(), "official" to LoginOfficialModal(), "tailscale" to LoginTsModal(), "server" to AddServerModal(),
        )) {
            runOnIdle { model.modals.clear(); model.modals.add(modal) }
            onNode(isDialog()).assertExists()
            capture("desktop-login-$name", 1200, 760)
        }
    }

    @Test fun phoneLoginDialogsRender() = runDesktopComposeUiTest(width = 368, height = 776) {
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            state = remember { PhoneUiState(scope).apply { applySnapshot(snapshot(signed = false)) } }
            Frame { PhoneShell(state) }
        }
        for ((name, modal) in listOf(
            "pick" to PhoneModal.LoginPick(), "official" to PhoneModal.LoginOfficial(),
            "tailscale" to PhoneModal.LoginTs(), "server" to PhoneModal.AddServer(),
        )) {
            runOnIdle { state.modals.clear(); state.modals.add(modal) }
            onNode(isDialog()).assertExists()
            capture("phone-login-$name", 368, 776)
        }
    }

    private fun remoteState() = RemoteSessionState(
        RemoteSessionInfo("远控界面检查", path = RemotePath("本地线路", "直连", RemoteSource.SERVER)),
        RemoteSessionActions(stop = {}, input = {}),
        RemoteRuntimeState(active = true, watchOnly = false),
        RemoteStatistics(framesPerSecond = 60f),
    )

    @Test fun phoneRemotePanelsAndKeyboardRender() = runDesktopComposeUiTest(width = 1000, height = 480) {
        val state = remoteState()
        val keymap = KeymapState()
        setContent { Frame { PhoneRemoteScreen(state, keymap, mediaContent = { modifier, _ -> Box(modifier.background(Color(0xFF223344))) }) } }
        for (page in listOf(RemotePanelPage.MAIN, RemotePanelPage.LINE, RemotePanelPage.DISPLAY, RemotePanelPage.PERIPH, RemotePanelPage.MORE)) {
            runOnIdle { state.openPanel(page) }
            capture("phone-remote-${page.name.lowercase()}", 1000, 480)
        }
        runOnIdle { state.closePanel(); state.keyboardTab = RemoteKeyboardTab.PC }
        onNodeWithContentDescription("收起键盘").assertExists()
        capture("phone-keyboard-pc", 1000, 480)
        runOnIdle { state.keyboardTab = RemoteKeyboardTab.SHORTCUTS }
        capture("phone-keyboard-shortcuts", 1000, 480)
    }

    @Test fun keymapEditingPagesRender() = runDesktopComposeUiTest(width = 1000, height = 480) {
        val keymap = KeymapState().apply { on = true; beginEdit() }
        setContent { Frame { KeymapEditOverlay(keymap, onToast = {}) } }
        capture("keymap-edit", 1000, 480)
        for (tab in KeymapTab.entries) {
            runOnIdle { keymap.enterPick(KeymapPick.SINGLE); keymap.tab = tab }
            onAllNodesWithText(tab.label).onFirst().assertExists()
            capture("keymap-${tab.name.lowercase()}", 1000, 480)
        }
        runOnIdle { keymap.enterPick(KeymapPick.COMBO) }
        capture("keymap-combo", 1000, 480)
        runOnIdle { keymap.enterPick(KeymapPick.VIEW_3D) }
        capture("keymap-3d", 1000, 480)
    }

    @Test fun desktopRemoteControlCenterRenders() = runDesktopComposeUiTest(width = 1200, height = 760) {
        val state = remoteState()
        setContent { Frame { RemoteWindow(state, mediaContent = { modifier, _ -> Box(modifier.background(Color(0xFF223344))) }) } }
        capture("desktop-remote", 1200, 760)
        onNodeWithText("控制中心").performClick()
        capture("desktop-control-center", 1200, 760)
        onNodeWithText("窗口").performClick()
        onNodeWithContentDescription("FPS 统计不透明度").assertExists()
        capture("desktop-control-window", 1200, 760)
        for ((title, name) in listOf("画质" to "quality", "外设" to "peripherals", "工具" to "tools",
            "更多" to "more", "线路" to "route", "安全" to "security", "串流详情" to "stream")) {
            onNodeWithText(title).performClick()
            capture("desktop-control-$name", 1200, 760)
        }
    }

    @Test fun scanViewAndConfirmedServerSheetRender() = runDesktopComposeUiTest(width = 368, height = 776) {
        var result by mutableStateOf<ScanResult?>(null)
        setContent { Frame { ScanScreen(result = result) } }
        onNodeWithText("服务器登录码、电脑上的登录码都能扫").assertExists()
        capture("phone-scan", 368, 776)
        runOnIdle { result = ScanResult.Server(ScanServerCode("家里的服务器", "https://relay.example", "")) }
        onNodeWithText("扫到服务器登录码").assertExists()
        onNodeWithText("添加服务器").assertExists()
        capture("phone-scan-result", 368, 776)
    }
}
