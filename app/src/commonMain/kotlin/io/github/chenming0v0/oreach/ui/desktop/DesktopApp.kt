// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.MediaContent
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.SecretGuideSeenStore
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
fun DesktopRoot(engine: EnginePort, secrets: SecretStore, officialServer: ServerProfile? = null,
    localDevice: LocalDevice? = null, mediaPlatform: MediaPlatformPort? = null, mediaContent: MediaContent? = null,
    windowActions: UiWindowActions = UiWindowActions.Unavailable,
    titleDragArea: @Composable (@Composable () -> Unit) -> Unit = { it() }, mounts: UiMounts = UiMounts(),
    systemSettingsPort: DesktopSystemSettingsPort = DesktopSystemSettingsPort.Unavailable) {
    val runtime = rememberUiRuntime(engine, secrets, officialServer, localDevice, mediaPlatform, windowActions)
    val scope = rememberCoroutineScope()
    val model = remember(runtime, secrets, systemSettingsPort) { DesktopModel(scope, runtime,
        guideSeenStore = SecretGuideSeenStore(secrets), systemSettingsPort = systemSettingsPort) }
    LaunchedEffect(model) { model.systemSettings.refreshAll() }
    LaunchedEffect(model, model.view, model.settingsTab) {
        if (model.view == DesktopView.Settings && model.settingsTab == "general") model.systemSettings.refreshAll()
    }
    val snapshot = runtime.state.collectAsState().value
    val systemDark = isSystemInDarkTheme()
    SideEffect { model.systemDark = systemDark; model.applySnapshot(snapshot) }
    OreachTheme(dark = model.dark) {
        CompositionLocalProvider(LocalOfficialQrLogin provides runtime.officialQrLogin) {
            DesktopApp(model, titleDragArea,
                sessionContent = { mounts.desktopSession(UiSessionMount(snapshot, runtime, mediaContent, { model.endSession() })) },
                guideContent = if (mounts.desktopGuide != null) { { mounts.desktopGuide.invoke(UiGuideMount(snapshot, model.guideScreen.name, model.guideReplay) { screen ->
                    model.view = when (screen) { "Servers" -> DesktopView.Servers; "Assist" -> DesktopView.Assist
                        "Settings" -> DesktopView.Settings; else -> DesktopView.All }
                }) } } else null)
        }
    }
}
