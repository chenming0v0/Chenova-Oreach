// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.LocalDevice
import io.github.chenming0v0.oreach.domain.ServerProfile
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.SecretGuideSeenStore
import io.github.chenming0v0.oreach.ui.guide.rememberGuideController
import io.github.chenming0v0.oreach.ui.guide.rememberGuideRegistry
import io.github.chenming0v0.oreach.ui.scan.LocalScanCamera
import io.github.chenming0v0.oreach.ui.scan.ScanCameraContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.domain.MediaPlatformPort
import io.github.chenming0v0.oreach.domain.MediaUiState
import io.github.chenming0v0.oreach.ui.MediaContent
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.protection.HostProtectionScreen
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter
import kotlinx.coroutines.delay

@Composable
fun PhoneApp(
    engine: EnginePort,
    secrets: SecretStore,
    officialServer: ServerProfile? = null,
    localDevice: LocalDevice? = null,
    mediaPlatform: MediaPlatformPort? = null,
    mediaContent: MediaContent? = null,
    onGuide: (() -> Unit)? = null,
    onScan: (() -> Unit)? = null,
    back: PhoneBackController? = null,
    mounts: UiMounts = UiMounts(),
    scanner: ScanCameraContent? = null,
    onWindowAppearance: ((Boolean, Color) -> Unit)? = null,
    retainedRuntime: UiRuntime? = null,
) {
    val runtime = rememberUiRuntime(engine, secrets, officialServer, localDevice, mediaPlatform, retainedRuntime = retainedRuntime)
    val scope = rememberCoroutineScope()
    val state = remember(runtime) { PhoneUiState(scope, runtime) }
    val snapshot = runtime.state.collectAsState().value
    val systemDark = isSystemInDarkTheme()
    var guideReplay by remember(runtime) { mutableStateOf(0) }
    val guideStore = remember(secrets) { SecretGuideSeenStore(secrets) }
    val guideRegistry = rememberGuideRegistry(guideStore)
    val guideTargets = remember(runtime) { GuideTargets() }
    val guideController = rememberGuideController()
    SideEffect { state.systemDark = systemDark; state.applySnapshot(snapshot) }
    OreachTheme(dark = state.dark, popupHost = !snapshot.hostProtected) {
        val fullscreen = state.session != null || state.top() is PhoneModal.Scan
        val background = if (fullscreen) Color.Black else OreachTheme.colors.bg
        SideEffect { onWindowAppearance?.invoke(fullscreen || state.dark, background) }
        CompositionLocalProvider(LocalPhoneGuideTargets provides guideTargets, LocalScanCamera provides scanner) {
            PhoneShell(state, snapshot.media, mediaContent, protectionSnapshot = snapshot,
                onGuide = onGuide ?: {
                    if (mounts.phoneGuide != null) guideReplay += 1 else {
                        state.closeAll()
                        state.selectTab(PhoneTab.Devices)
                        guideController.replay()
                    }
                },
                onScan = onScan, back = back,
                guideBack = guideController::skip,
                sessionContent = {
                    mounts.phoneSession(UiSessionMount(snapshot, runtime, mediaContent, state::closeSession,
                        guideRegistry = guideRegistry, guideUnobstructed = state.top() == null))
                },
                guideContent = {
                    if (mounts.phoneGuide != null) mounts.phoneGuide.invoke(UiGuideMount(snapshot,
                        state.detailId?.let { "device:$it" } ?: state.tab.name, guideReplay) { screen ->
                        PhoneTab.entries.firstOrNull { it.name == screen }?.let(state::selectTab)
                            ?: screen.removePrefix("device:").takeIf { screen.startsWith("device:") }?.let(state::openDevice)
                    }) else PhoneGuideHost(state, guideRegistry, guideTargets, guideController)
                })
        }
    }
}

@Composable
fun PhoneShell(
    state: PhoneUiState,
    mediaState: MediaUiState? = null,
    mediaContent: MediaContent? = null,
    onGuide: (() -> Unit)? = null,
    onScan: (() -> Unit)? = null,
    back: PhoneBackController? = null,
    sessionContent: (@Composable () -> Unit)? = null,
    guideContent: (@Composable () -> Unit)? = null,
    guideBack: (() -> Boolean)? = null,
    protectionSnapshot: UiSnapshot = state.snapshot,
) {
    val c = OreachTheme.colors
    val pageStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    DisposableEffect(back) { onDispose { back?.handler = null } }
    SideEffect {
        back?.handler = {
            when {
                protectionSnapshot.hostProtected -> true
                state.modals.any { it is PhoneModal.Settings } -> { state.pop(); true }
                state.session == null && guideBack?.invoke() == true -> true
                state.top() != null -> { state.pop(); true }
                state.session != null -> back?.sessionHandler?.invoke() ?: run { state.closeSession(); true }
                state.detailId != null -> { state.closeDetail(); true }
                else -> false
            }
        }
    }
    if (protectionSnapshot.hostProtected) {
        HostProtectionScreen(protectionSnapshot) { state.perform(UiAction.Stop) }
        return
    }
    val settings = if (state.session == null) state.modals.filterIsInstance<PhoneModal.Settings>().lastOrNull() else null
    Box(Modifier.fillMaxSize().background(c.bg)) {
        if (state.session != null) {
            CompositionLocalProvider(LocalPhoneBack provides back) {
                if (sessionContent != null) sessionContent() else PhoneSessionScreen(state, mediaState, mediaContent)
            }
        } else if (settings != null) {
            PhoneSettingsHost(state, settings)
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).widthIn(max = 792.dp).fillMaxWidth()) {
                    val detailId = state.detailId
                    val viewKey = if (detailId != null) "device:$detailId" else state.tab.name
                    val reduced = LocalPrototypeMotion.current.reduced
                    val pageTransition = updateTransition(viewKey, label = "phone-page")
                    pageTransition.AnimatedContent(
                        transitionSpec = {
                            val intoDetail = targetState.startsWith("device:") && !initialState.startsWith("device:")
                            val fromDetail = !targetState.startsWith("device:") && initialState.startsWith("device:")
                            when {
                                reduced -> fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                                intoDetail -> (slideInHorizontally(tween(380)) { it / 5 } + fadeIn(tween(260))) togetherWith fadeOut(tween(160))
                                fromDetail && targetState == PhoneTab.Devices.name -> EnterTransition.None togetherWith fadeOut(tween(160))
                                fromDetail -> (slideInHorizontally(tween(380)) { -it / 5 } + fadeIn(tween(260))) togetherWith fadeOut(tween(160))
                                else -> (slideInVertically(tween(320)) { it / 22 } + fadeIn(tween(240))) togetherWith fadeOut(tween(150))
                            }
                        },
                    ) { key ->
                        val activeTargets = if (key == viewKey) LocalPhoneGuideTargets.current else null
                        CompositionLocalProvider(LocalPhoneGuideTargets provides activeTargets) {
                            pageStates.SaveableStateProvider(key) {
                                when {
                                    key.startsWith("device:") -> {
                                        val device = state.currentDetail()?.takeIf { it.id == key.removePrefix("device:") }
                                        if (device != null) PhoneDevicePage(state, device)
                                        else if (key == viewKey && state.detailId != null) {
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                PText("正在更新设备…", PhoneType.body, c.onSurface2)
                                            }
                                        }
                                    }
                                    key == PhoneTab.Devices.name -> PhoneDevicesPage(
                                        state,
                                        enterFromDetail = key == viewKey && pageTransition.currentState.startsWith("device:"),
                                    )
                                    key == PhoneTab.Assist.name -> PhoneAssistPage(state)
                                    key == PhoneTab.Servers.name -> PhoneServersPage(state)
                                    else -> PhoneMinePage(state, onGuide, onScan)
                                }
                            }
                        }
                    }
                }
                if (state.detailId == null) PhoneNavigation(state)
            }
        }

        if (settings == null) {
            when (val top = state.top()) {
                is PhoneModal.Scan -> PhoneScanPage(state, top)
                is PhoneModal.Privileges -> PhonePrivilegePage(state, top)
                null -> Unit
                else -> PhoneModalHost(state)
            }
            guideContent?.invoke()
        }

        val toast = state.toastMessage
        if (toast != null) {
            LaunchedEffect(toast.id) {
                delay(2000)
                state.dismissToast(toast.id)
            }
            val hasNavigation = state.detailId == null && state.session == null && settings == null
            Box(Modifier.fillMaxSize().padding(bottom = if (hasNavigation) 100.dp else 36.dp), contentAlignment = Alignment.BottomCenter) {
                Box(
                    Modifier.widthIn(max = 342.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xF0242424))
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                ) {
                    PText(toast.text, PhoneType.bodyTight, Color.White, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun PhoneNavigation(state: PhoneUiState) {
    val c = OreachTheme.colors
    var visitedTab by remember { mutableStateOf(state.tab) }
    var tabChange by remember { mutableStateOf(0) }
    SideEffect { if (visitedTab != state.tab) { visitedTab = state.tab; tabChange++ } }
    Row(
        Modifier.fillMaxWidth().height(80.dp).background(c.nav)
            .semantics { isTraversalGroup = true; contentDescription = "底部导航" }
            .drawBehind { drawLine(c.divider, start = androidx.compose.ui.geometry.Offset(0f, 0f), end = androidx.compose.ui.geometry.Offset(size.width, 0f), strokeWidth = 1.dp.toPx()) }
            .padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 20.dp),
    ) {
        PhoneTab.entries.forEach { tab ->
            val active = state.tab == tab && state.detailId == null
            val guideId = when (tab) {
                PhoneTab.Assist -> GuideTargetIds.NAV_ASSIST
                PhoneTab.Servers -> GuideTargetIds.NAV_SERVERS
                PhoneTab.Mine -> GuideTargetIds.NAV_ME
                PhoneTab.Devices -> null
            }
            val target = if (guideId == null) Modifier else Modifier.guide(guideId)
            Pressable(Modifier.weight(1f).then(target), scale = 0.93f, onClick = { state.selectTab(tab) }) {
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val iconMotion = if (active && tabChange > 0) Modifier.prototypeEnter(kind = PrototypeEnter.Pop, sequenceKey = tabChange) else Modifier
                    Box(iconMotion) { PhoneIcon(tab.icon, 26.dp, if (active) c.primary else c.onSurface2, if (active) 2f else 1.7f) }
                    Spacer(Modifier.height(4.dp))
                    PText(
                        tab.label,
                        PhoneType.nav.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal),
                        if (active) c.primary else c.onSurface2,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneSessionScreen(state: PhoneUiState, mediaState: MediaUiState?, mediaContent: MediaContent?) {
    val session = state.session ?: return
    val c = OreachTheme.colors
    val live = mediaState?.takeIf { it.authorization != null }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (live != null && mediaContent != null) {
            mediaContent(live, Modifier.fillMaxSize())
        } else {
            PText(mediaState?.phase?.label ?: "等待实际媒体授权", PhoneType.bodyTight, Color.White)
        }
        Box(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhoneIconButton("chev-l", size = 38.dp, iconSize = 24.dp, tint = Color.White) { state.closeSession() }
                Column(Modifier.weight(1f)) {
                    PText(session.name, PhoneType.rowTitle, Color.White, maxLines = 1)
                    PText(
                        "${session.pathName} · ${if (session.relay) "中转" else "打洞直连"}",
                        PhoneType.caption, Color.White.copy(alpha = 0.7f), maxLines = 1,
                    )
                }
                if (session.relay) PhoneTag("中转", c.fair)
                Pressable(
                    Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(Color.White.copy(alpha = 0.14f)),
                    onClick = { state.closeSession() },
                ) {
                    Box(Modifier.padding(horizontal = 14.dp).fillMaxSize(), contentAlignment = Alignment.Center) {
                        PText("断开", PhoneType.small, Color.White)
                    }
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                .clip(RoundedCornerShape(18.dp)).background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SignalBars(if (mediaState?.firstFrame == true) "good" else "off", Color(0xFF5EF29B))
            PText("端到端加密", PhoneType.caption, Color.White.copy(alpha = 0.75f))
            Box(Modifier.width(1.dp).height(12.dp).background(Color.White.copy(alpha = 0.2f)))
            PText(if (session.relay) "中继" else "P2P", PhoneType.caption, Color.White.copy(alpha = 0.75f))
        }
    }
}
