// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.PhoneShell
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Image
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 只渲染真实列表和侧栏，不启动引擎或窗口。两个平台分别使用各自的本机身份。 */
class DeviceGroupingRenderTest {
    private val pc = "HEI1491"
    private val phone = "24117RK2CC"
    private val alias = "renamed-node-mofo"
    private val profile = ServerProfile("official", "官方服务器", "https://official.example", source = IdentitySource.Official)

    private fun devices(mobile: Boolean, officialOnline: Boolean, tsOnline: Boolean, extraServer: Boolean = false): UiSnapshot {
        val local = RemoteDevice(profile.id, "a".repeat(64), if (mobile) phone else pc,
            if (mobile) "android" else "windows", true, true, 2000)
        val remote = RemoteDevice(profile.id, "c".repeat(64), if (mobile) pc else phone,
            if (mobile) "windows" else "android", officialOnline, officialOnline, if (officialOnline) 2000 else 900)
        val control = ControlProfile(profile.id, profile.source, profile.url, "instance", "account", local.id,
            true, 2000, 2000, 2000, 2000, emptyList())
        val ts = TailscaleState(initialized = true, loggedIn = true, displayName = "HEI", backendState = "Running",
            selfId = "self", selfName = "local-mofo", addresses = listOf("100.64.0.1"),
            peers = listOf(TailscalePeer(if (mobile) "remote-pc" else "remote-phone", alias, listOf("100.64.0.2"),
                tsOnline, "unknown", null, null, sameAccount = true, ornovaDeviceId = remote.id)))
        val profiles = if (extraServer) listOf(profile, ServerProfile("home", "家庭服务器", "https://home.example")) else listOf(profile)
        return UiSnapshot(nowMillis = 1_000_000, tailscale = ts,
            connection = ConnectionState(phase = LinkPhase.Idle, info = EngineInfo("v", "p", local.id, "key", emptyMap())),
            account = AccountState(localDevice = LocalDevice(local.name, local.platform), loaded = true, now = 1000,
                profiles = profiles, controls = profiles.associate { it.id to control.copy(profileId = it.id, source = it.source,
                    origin = it.url, instanceId = "instance-${it.id}") },
                identities = profiles.map { LoginIdentity(it.id, it.source, it.name, "HEI", "account", 1, 2000) } + requireNotNull(ts.identity),
                servers = profiles.associate { it.id to ServerSnapshot(listOf(local.copy(profileId = it.id),
                    remote.copy(profileId = it.id)), devicesSupported = true) }))
    }

    private fun localOnlySnapshot(mobile: Boolean, loggedIn: Boolean = true): UiSnapshot {
        val base = devices(mobile, officialOnline = false, tsOnline = false)
        return base.copy(
            account = base.account.copy(
                identities = if (loggedIn) base.account.identities else emptyList(),
                servers = base.account.servers.mapValues { (_, server) ->
                    server.copy(devices = server.devices.filter { it.id == "a".repeat(64) })
                },
            ),
            tailscale = base.tailscale.copy(loggedIn = loggedIn, peers = emptyList()),
        )
    }

    private class Actions(snapshot: UiSnapshot) : UiActions {
        override val state = MutableStateFlow(snapshot)
        val calls = mutableListOf<UiAction>()
        override suspend fun dispatch(action: UiAction): UiResult {
            calls += action
            return UiResult.Accepted()
        }
    }

    @Composable
    private fun Frame(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true, decorations = false)) {
            OreachTheme(dark = true, popupHost = false, content = content)
        }
    }

    private fun ComposeUiTest.capture(name: String, width: Int, height: Int) {
        val bitmap = onAllNodes(isRoot()).onFirst().captureToImage()
        assertEquals(width, bitmap.width)
        assertEquals(height, bitmap.height)
        val directory = System.getenv("OREACH_CONNECTION_SCREENSHOTS")?.takeIf { it.isNotBlank() } ?: return
        val output = File(directory, "$name.png")
        output.parentFile.mkdirs()
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { output.writeBytes(it.bytes) }
        }
    }

    private fun ComposeUiTest.checkList(localName: String, remoteName: String, extraServer: Boolean = false) {
        val sidebar = hasAnyAncestor(hasContentDescription("导航"))
        onNode(hasText(remoteName) and !sidebar, useUnmergedTree = true).assertIsDisplayed()
        onNode(hasText(localName) and !sidebar, useUnmergedTree = true).assertDoesNotExist()
        onNode(hasText("本机") and !sidebar, useUnmergedTree = true).assertDoesNotExist()
        val tags = if (extraServer) listOf("官方", "家庭服务器", "TS") else listOf("官方", "TS")
        for (tag in tags) {
            val labels = onAllNodes(hasText(tag) and !sidebar, useUnmergedTree = true)
            labels.assertCountEquals(1)
            labels[0].assertIsDisplayed()
        }
        onNodeWithText(alias, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("TS 组网节点", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun bothOffline() = desktop("desktop-devices", officialOnline = false, tsOnline = false)
    @Test fun onlyTailnetOnline() = desktop("desktop-devices-ts", officialOnline = false, tsOnline = true)
    @Test fun onlyOfficialOnline() = desktop("desktop-devices-official", officialOnline = true, tsOnline = false)
    @Test fun bothOnline() = desktop("desktop-devices-online", officialOnline = true, tsOnline = true)
    @Test fun compactSidebar() = desktop("desktop-devices-small", false, false, 620, 540)

    private fun desktop(name: String, officialOnline: Boolean, tsOnline: Boolean,
        width: Int = 1200, height: Int = 759) = runDesktopComposeUiTest(width = width, height = height) {
        val fake = Actions(devices(false, officialOnline, tsOnline))
        lateinit var model: DesktopModel
        setContent {
            val scope = rememberCoroutineScope()
            model = remember { DesktopModel(scope, fake).apply {
                view = DesktopView.All
                applySnapshot(fake.state.value)
                bannerVisible = false
            } }
            Frame { DesktopApp(model, guideContent = {}) }
        }
        val sidebar = hasAnyAncestor(hasContentDescription("导航"))
        onNode(hasText(phone) and sidebar, useUnmergedTree = true).assertIsDisplayed()
        for (tag in listOf("官方", "TS")) {
            onNode(hasText(tag) and sidebar, useUnmergedTree = true).assertDoesNotExist()
        }
        onNode(hasText(pc) and sidebar, useUnmergedTree = true).assertDoesNotExist()
        checkList(pc, phone)
        runOnIdle {
            assertEquals(DesktopView.All, model.view)
            assertTrue(fake.calls.isEmpty())
            assertNull(model.session)
            assertTrue(model.modals.isEmpty())
            val rows = model.visibleDevices()
            assertEquals(1, rows.size)
            assertTrue(rows.none { it.local })
            val target = rows.single()
            assertEquals(listOf("official", "ts"), target.via)
            assertEquals(officialOnline || tsOnline, target.online)
            assertEquals("android", target.os)
            val useTs = tsOnline && !officialOnline
            assertEquals(if (useTs) TAILSCALE_IDENTITY else profile.id, target.profileId)
            assertEquals(if (useTs) "remote-phone" else "c".repeat(64), target.did)
        }
        capture(name, width, height)
        if (officialOnline || tsOnline) {
            onNode(hasText(phone) and !sidebar, useUnmergedTree = true).performTouchInput { click() }
            runOnIdle {
                val target = fake.state.value.deviceRows().single { !it.local }
                assertEquals(DesktopView.Device(target.key), model.view)
                assertEquals(UiAction.Discover(target.device), fake.calls.single())
            }
        }
    }

    @Test fun desktopLocalOnlyShowsOtherDevicesEmptyState() = desktopEmptyState(mobile = false)
    @Test fun phoneLocalOnlyShowsOtherDevicesEmptyState() = desktopEmptyState(mobile = true)
    @Test fun desktopLoggedOutKeepsLoginEntry() = desktopLoginEntry(mobile = false)
    @Test fun phoneLoggedOutKeepsLoginEntry() = desktopLoginEntry(mobile = true)

    private fun desktopEmptyState(mobile: Boolean) = runDesktopComposeUiTest(width = if (mobile) 368 else 1200,
        height = if (mobile) 776 else 759) {
        val fake = Actions(localOnlySnapshot(mobile))
        lateinit var model: DesktopModel
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            if (mobile) {
                state = remember { PhoneUiState(scope, fake).apply { applySnapshot(fake.state.value) } }
                Frame { PhoneShell(state) }
            } else {
                model = remember { DesktopModel(scope, fake).apply {
                    view = DesktopView.All
                    applySnapshot(fake.state.value)
                    bannerVisible = false
                } }
                Frame { DesktopApp(model, guideContent = {}) }
            }
        }
        onNodeWithText("暂无其他设备", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("去登录", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText(if (mobile) phone else pc, useUnmergedTree = true).assertDoesNotExist()
        runOnIdle {
            val rows = if (mobile) state.visibleDevices() else model.visibleDevices()
            assertTrue(rows.isEmpty())
            assertTrue(fake.calls.isEmpty())
        }
    }

    private fun desktopLoginEntry(mobile: Boolean) = runDesktopComposeUiTest(width = if (mobile) 368 else 1200,
        height = if (mobile) 776 else 759) {
        val fake = Actions(localOnlySnapshot(mobile, loggedIn = false))
        lateinit var model: DesktopModel
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            if (mobile) {
                state = remember { PhoneUiState(scope, fake).apply { applySnapshot(fake.state.value) } }
                Frame { PhoneShell(state) }
            } else {
                model = remember { DesktopModel(scope, fake).apply {
                    view = DesktopView.All
                    applySnapshot(fake.state.value)
                    bannerVisible = false
                } }
                Frame { DesktopApp(model, guideContent = {}) }
            }
        }
        onNodeWithText("去登录", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun phoneDeviceList() = phoneList(368, extraServer = false)
    @Test fun narrowPhoneShowsAllSourceTags() = phoneList(320, extraServer = true)

    private fun phoneList(width: Int, extraServer: Boolean) = runDesktopComposeUiTest(width = width, height = 776) {
        val fake = Actions(devices(mobile = true, officialOnline = true, tsOnline = true, extraServer = extraServer))
        lateinit var mobile: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            mobile = remember { PhoneUiState(scope, fake).apply { applySnapshot(fake.state.value) } }
            Frame { PhoneShell(mobile) }
        }
        checkList(phone, pc, extraServer)
        runOnIdle {
            assertNull(mobile.detailId)
            assertTrue(fake.calls.isEmpty())
            assertNull(mobile.session)
            assertTrue(mobile.modals.isEmpty())
            val rows = mobile.visibleDevices()
            assertEquals(1, rows.size)
            assertTrue(rows.none { it.local })
            val expected = if (extraServer) listOf("official", "server:home", "ts") else listOf("official", "ts")
            val remote = rows.single()
            assertEquals(expected, remote.via)
            assertEquals(pc, remote.name)
            assertTrue(remote.canRequestControl)
        }
        capture(if (extraServer) "phone-devices-narrow" else "phone-devices", width, 776)
        onNodeWithText(pc, useUnmergedTree = true).performTouchInput { click() }
        runOnIdle {
            val target = fake.state.value.deviceRows().single { !it.local }
            assertEquals(target.key, mobile.detailId)
            assertEquals(UiAction.Discover(target.device), fake.calls.single())
        }
    }
}
