// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.clickable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.MediaContent
import io.github.chenming0v0.oreach.ui.guide.GuideRegistry

@Composable
fun rememberUiRuntime(engine: EnginePort, secrets: SecretStore, officialServer: ServerProfile? = null,
    localDevice: LocalDevice? = null, mediaPlatform: MediaPlatformPort? = null,
    window: UiWindowActions = UiWindowActions.Unavailable, retainedRuntime: UiRuntime? = null): UiRuntime {
    // 应用持有的运行时由平台管理生命周期，界面只附着现有实例。
    if (retainedRuntime != null) return retainedRuntime
    val scope = rememberCoroutineScope()
    val runtime = remember(engine, secrets, officialServer, localDevice, mediaPlatform, window) {
        UiRuntime(engine, secrets, scope, officialServer, localDevice, mediaPlatform, window)
    }
    DisposableEffect(runtime) { runtime.start(); onDispose { runtime.dispose() } }
    return runtime
}

data class UiSessionMount(
    val snapshot: UiSnapshot,
    val actions: UiActions,
    val mediaContent: MediaContent?,
    val onStop: () -> Unit,
    val guideRegistry: GuideRegistry? = null,
    val guideUnobstructed: Boolean = true,
    val onRetry: (() -> Unit)? = null,
)
data class UiGuideMount(val snapshot: UiSnapshot, val screen: String, val replay: Int, val navigate: (String) -> Unit)

/** 正式会话默认挂载完整远控根；预览仍可显式覆盖同一兼容槽。 */
class UiMounts(
    val phoneSession: @Composable (UiSessionMount) -> Unit = { UiPhoneRemoteMount(it) },
    val desktopSession: @Composable (UiSessionMount) -> Unit = { UiDesktopRemoteMount(it) },
    val phoneGuide: (@Composable (UiGuideMount) -> Unit)? = null,
    val desktopGuide: (@Composable (UiGuideMount) -> Unit)? = null,
)

@Composable
fun UiSessionSurface(mount: UiSessionMount) {
    if (mount.snapshot.mediaClientIsLocal) return
    Column(Modifier.fillMaxSize().background(Color.Black).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val style = TextStyle(color = Color.White, fontSize = 14.sp)
        BasicText(mount.snapshot.media.phase.label, style = style)
        if (mount.snapshot.mode == UiSessionMode.View) BasicText("观看模式", style = style)
        mount.snapshot.media.notice?.let { BasicText(it.message, style = style) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            mount.mediaContent?.invoke(mount.snapshot.media, Modifier.fillMaxSize())
                ?: BasicText("当前平台尚未接入画面展示", style = style)
        }
        BasicText("断开", Modifier.clickable(onClick = mount.onStop).padding(12.dp), style = style)
    }
}
