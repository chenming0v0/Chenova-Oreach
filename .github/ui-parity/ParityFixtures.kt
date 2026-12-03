package io.github.chenming0v0.oreach.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.ui.desktop.RemoteWindow
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.scan.ScanCameraContent
import io.github.chenming0v0.oreach.ui.session.HideBarMode
import io.github.chenming0v0.oreach.ui.session.PhoneRemoteScreen
import io.github.chenming0v0.oreach.ui.session.RemotePath
import io.github.chenming0v0.oreach.ui.session.RemoteRuntimeState
import io.github.chenming0v0.oreach.ui.session.RemoteSessionActions
import io.github.chenming0v0.oreach.ui.session.RemoteSessionInfo
import io.github.chenming0v0.oreach.ui.session.RemoteSessionState
import io.github.chenming0v0.oreach.ui.session.RemoteSource
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

internal fun seedParityDeviceLibrary(secrets: SecretStore) {
    val now = Clock.System.now().toEpochMilliseconds()
    val entries = listOf("6a".repeat(32) to "演示伙伴设备", "7b".repeat(32) to "演示备用伙伴")
    secrets.write("device-library", buildJsonObject {
        put("items", JsonArray(entries.mapIndexed { index, (id, name) -> buildJsonObject {
            put("id", id)
            put("name", name)
            put("profile_id", DemoFixtures.official.id)
            put("favorite", index == 0)
            put("last_connected_at", now - (index + 1) * 60_000L)
            put("recent_path", "官方服务器")
        } }))
    }.toString())
}

internal const val PARITY_QR_ID = "42424242424242424242424242424242"

internal fun parityScanner(fixture: String): ScanCameraContent? = when (fixture) {
    "scan-finder", "scan-server", "scan-desktop" -> { modifier, detected, _ ->
        Box(modifier.background(Color(0xFF0D1320)))
        LaunchedEffect(fixture) {
            if (fixture == "scan-server") {
                delay(800)
                detected("""{"name":"演示服务器","url":"https://new.preview.example.invalid","fingerprint":"${"A1".repeat(32)}"}""")
            } else if (fixture == "scan-desktop") {
                delay(800)
                detected("ornova://desktop-login/$PARITY_QR_ID")
            }
        }
    }
    else -> null
}

@Composable
internal fun ParityRemoteFixture(platform: String, dark: Boolean) {
    val keymapFixture = parameter("keymap") == "on"
    val inputCase = parameter("input-case")
    val windowControls = platform == "windows" && parameter("window-controls") == "on"
    var windowMaximized by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val info = remember { RemoteSessionInfo("演示工作站", path = RemotePath("演示线路", "官方", RemoteSource.OFFICIAL)) }
    val state = remember {
        val actions = RemoteSessionActions(
            stop = {}, input = {}, mouseButtonsAvailable = inputCase != "wheel-only",
            wheelAvailable = inputCase != "mouse-buttons-only",
            maximize = if (windowControls) ({ windowMaximized = !windowMaximized }) else null,
            submitTypedText = { _, receipt ->
                scope.launch {
                    delay(900)
                    receipt(inputCase != "text-rejected")
                }
                Unit
            },
        )
        RemoteSessionState(info, actions, RemoteRuntimeState(active = true, watchOnly = false)).apply {
            if (keymapFixture) hideBar = HideBarMode.NEVER
        }
    }
    val keymap = remember { KeymapState(sessionOnly = true).apply { on = keymapFixture } }
    OreachTheme(dark = dark) {
        if (platform == "android") PhoneRemoteScreen(state, keymap, mediaContent = { modifier, _ -> ParityBackdrop(modifier) })
        else RemoteWindow(state, mediaContent = { modifier, _ -> ParityBackdrop(modifier) }, windowMaximized = windowMaximized)
    }
}

@Composable
private fun ParityBackdrop(modifier: Modifier) {
    Box(modifier.background(Brush.linearGradient(listOf(Color(0xFF152A5E), Color(0xFF070B1B)))))
}
