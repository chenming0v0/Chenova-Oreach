// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.phone.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import org.jetbrains.skia.Image

class LocalDeviceUiTest {
    @get:Rule val compose = createComposeRule()
    private fun snapshot(): UiSnapshot {
        val profile = ServerProfile("official", "官方", "https://official.example", source = IdentitySource.Official)
        return UiSnapshot(nowMillis = 1_000_000,
            account = AccountState(now = 1000, localDevice = LocalDevice("HEI1491", "windows"), profiles = listOf(profile),
                identities = listOf(LoginIdentity("official", IdentitySource.Official, "官方", "alice", "account", 1, 2000)),
                controls = mapOf("official" to ControlProfile("official", IdentitySource.Official, profile.url, "instance", "account", "local",
                    true, 2000, 0, 2000, 2000, emptyList())),
                servers = mapOf("official" to ServerSnapshot(devices = listOf(RemoteDevice("official", "local", "HEI1491", "windows", true, false, 2000))))),
            tailscale = TailscaleState(loggedIn = true, selfId = "node-local", selfName = "ts-hei1491", addresses = listOf("100.64.0.1")))
    }
    private class Actions(value: UiSnapshot) : UiActions {
        override val state = MutableStateFlow(value)
        val calls = mutableListOf<UiAction>()
        override suspend fun dispatch(action: UiAction): UiResult { calls += action; return UiResult.Accepted() }
    }

    @Test fun localDesktopShowsSourcesAndDispatchesExplicitListenerAction() {
        val actions = Actions(snapshot())
        lateinit var model: DesktopModel
        compose.setContent {
            val scope = rememberCoroutineScope()
            model = remember { DesktopModel(scope, actions).apply { applySnapshot(actions.state.value) } }
            OreachTheme { Box(Modifier.size(900.dp, 680.dp).background(OreachTheme.colors.bg)) { DevicePage(model, model.devices.single()) } }
        }
        compose.onAllNodesWithText("官方", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("TS", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("本机", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TS 已联网 · 尚未开启远程协助").assertExists()
        compose.onNodeWithText("该设备当前不接收远程协助请求").assertDoesNotExist()
        compose.onNodeWithContentDescription("允许 Tailscale 远程协助").performClick()
        compose.runOnIdle { assertEquals(listOf(UiAction.ListenTailnet(true)), actions.calls) }
        val file = File("build/reports/device-readiness/desktop-local.png")
        file.parentFile.mkdirs()
        Image.makeFromBitmap(compose.onRoot().captureToImage().asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { file.writeBytes(it.bytes) }
        }
    }

    @Test fun localPhoneShowsListeningStateInsteadOfConnectingToSelf() {
        val actions = Actions(snapshot())
        lateinit var state: PhoneUiState
        compose.setContent {
            val scope = rememberCoroutineScope()
            state = remember { PhoneUiState(scope, actions).apply { applySnapshot(actions.state.value) } }
            OreachTheme { Box(Modifier.size(400.dp, 800.dp).background(OreachTheme.colors.bg)) { PhoneDevicePage(state, state.devices.single()) } }
        }
        compose.onNodeWithText("本机 · 官方 · TS").assertExists()
        compose.onNodeWithContentDescription("允许 Tailscale 远程协助").performClick()
        compose.runOnIdle { assertEquals(listOf(UiAction.ListenTailnet(true)), actions.calls) }
    }
}
