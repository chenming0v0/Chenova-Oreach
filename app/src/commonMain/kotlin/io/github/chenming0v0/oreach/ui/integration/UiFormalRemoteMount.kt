// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.ui.guide.GuideScreen
import io.github.chenming0v0.oreach.ui.guide.SecretGuideSeenStore
import io.github.chenming0v0.oreach.ui.keymap.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.coroutines.*
import kotlin.time.TimeSource

@Composable
fun UiPhoneRemoteMount(mount: UiSessionMount) = FormalRemoteMount(mount, phone = true)
@Composable
fun UiDesktopRemoteMount(mount: UiSessionMount) = FormalRemoteMount(mount, phone = false)

@Composable
private fun FormalRemoteMount(mount: UiSessionMount, phone: Boolean) {
    val auth = mount.snapshot.media.authorization
    if (auth == null || auth.role != MediaRole.Client || mount.snapshot.preview) { UiSessionSurface(mount); return }
    key(auth.sessionId, auth.generation) { RemoteMountSession(mount, phone) }
}

@Composable
private fun RemoteMountSession(mount: UiSessionMount, phone: Boolean) {
    val platform = LocalUiRemotePlatform.current
    val presentation = platform?.presentation?.invoke(mount.snapshot.media) ?: UiRemotePresentation()
    val currentMount = rememberUpdatedState(mount)
    val currentPresentation = rememberUpdatedState(presentation)
    val currentPlatform = rememberUpdatedState(platform)
    val runtime = mount.actions as? UiRuntime
    val localScope = rememberCoroutineScope()
    val scope = runtime?.scope ?: localScope
    val auth = requireNotNull(mount.snapshot.media.authorization)
    var message by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var loadingError by remember { mutableStateOf<String?>(null) }
    var profile by remember { mutableStateOf<KeymapProfile?>(null) }
    var guideSeen by remember { mutableStateOf(true) }
    val storage = remember(runtime) { runtime?.let { SecretKeymapStorage(it.secrets) } }
    val guideStore = remember(runtime) { runtime?.let { SecretGuideSeenStore(it.secrets) } }
    val profileId = if (phone) "phone" else "desktop"
    LaunchedEffect(storage, retry) {
        loadingError = null
        try {
            profile = storage?.load(profileId) ?: KeymapProfile()
            guideSeen = withContext(Dispatchers.Default) { guideStore?.read()?.contains(GuideScreen.REMOTE.key) ?: true }
            loaded = true
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { loadingError = "读取键位或引导记录失败，请重试" }
    }
    var inputRevision by remember { mutableStateOf(0) }
    val bridge = remember(mount.actions, auth.sessionId, auth.generation, mount.snapshot.media.target, inputRevision) {
        UiRemoteInputBridge(mount.actions, auth.sessionId, auth.generation, mount.snapshot.media.target, scope,
            { currentPresentation.value }, { message = it })
    }
    DisposableEffect(bridge) { onDispose { bridge.close() } }
    val clock = remember { TimeSource.Monotonic.markNow() }
    var elapsed by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) { while (isActive) { elapsed = clock.elapsedNow().inWholeSeconds; delay(1_000) } }
    val snapshot = mount.snapshot
    val permitted = snapshot.mode == UiSessionMode.Control && snapshot.media.canControl
    val canPresent = snapshot.media.canPresent
    val presentationInput: (RemoteInputEvent) -> Unit = remember(bridge) {
        { event ->
            val blocked = currentPresentation.value.inputSuspended || currentPresentation.value.pictureInPicture
            if (!blocked || event is RemoteInputEvent.Button && !event.down) bridge.input(event)
        }
    }
    val actions = RemoteSessionActions(
        stop = { bridge.submit(UiAction.Stop) },
        input = presentationInput.takeIf { snapshot.media.target != null && presentation.input.any && snapshot.media.platform.inputAvailable },
        setVolume = if (canPresent && snapshot.media.platform.volumeAvailable) ({ bridge.submit(UiAction.SetVolume(it)) }) else null,
        setInputEnabled = if (permitted && snapshot.media.platform.inputAvailable) ({ bridge.submit(UiAction.SetInputEnabled(it)) }) else null,
        setFullscreen = if (canPresent && snapshot.media.platform.fullscreenAvailable) ({ bridge.submit(UiAction.SetFullscreen(it)) }) else null,
        selectNextLine = { bridge.submit(UiAction.SelectRoute(it)) },
        saveNextStream = if (canPresent && snapshot.media.streamConfiguration.capability.canConfigureNextStart) ({ value: io.github.chenming0v0.oreach.domain.StreamPreference ->
            scope.launch {
                val current = currentMount.value
                val active = current.snapshot.media.authorization
                if (active == null || active.sessionId != auth.sessionId || active.generation != auth.generation) return@launch
                message = when (val result = current.actions.dispatch(UiAction.SaveNextStreamConfiguration(value))) {
                    is UiResult.Completed -> result.message
                    is UiResult.Accepted -> result.message
                    is UiResult.Unavailable -> result.reason
                }
            }
            Unit
        }) else null,
        changeCurrentStream = if (canPresent && mount.actions.inputBarrier != null &&
            snapshot.media.streamConfiguration.currentStream?.options != null &&
            !snapshot.media.streamConfiguration.currentStreamRetired) ({ value ->
            val target = snapshot.media.target
            if (target != null) scope.launch {
                val current = currentMount.value
                val active = current.snapshot.media.authorization
                if (active == null || active.sessionId != auth.sessionId || active.generation != auth.generation || current.snapshot.media.target != target) return@launch
                val result = current.actions.dispatch(UiAction.ChangeCurrentStreamConfiguration(target, value))
                val latest = currentMount.value.snapshot.media
                if (latest.authorization?.sessionId == auth.sessionId && latest.target == target) message = when (result) {
                    is UiResult.Completed -> result.message
                    is UiResult.Accepted -> result.message
                    is UiResult.Unavailable -> result.reason
                }
            }
            Unit
        }) else null,
        minimize = presentation.minimize, restore = presentation.restore, maximize = presentation.maximize,
        enterPip = presentation.enterPip?.takeIf { canPresent && !snapshot.media.stopBusy }?.let { enter ->
            {
                // 排空虚拟输入并发送 release_all，再交给平台关闭原生输入和进入 PiP。
                bridge.close()
                scope.launch {
                    try { bridge.join(); enter() } finally { inputRevision++ }
                }
                Unit
            }
        },
        touchModeAvailable = presentation.touchModeAvailable, tabletModeAvailable = false,
        rightButtonAvailable = presentation.rightButtonAvailable, pinchZoomAvailable = presentation.pinchZoomAvailable,
    )
    val info = snapshot.remoteInfo()
    val confirmed = presentation.withPresentation(snapshot.remoteRuntime(presentation, elapsed))
    val statistics = snapshot.remoteStatistics()
    val remote = remember { RemoteSessionState(info, actions, confirmed, statistics).apply { if (phone) touchMode = TouchMode.TOUCH } }
    SideEffect { remote.update(info, confirmed, statistics, actions) }
    // 读取失败/重试与正式根切换时移动同一内容；不重新登记或销毁原生Surface。
    val surface = remember {
        movableContentOf<Modifier, RemoteSurfaceOptions> { modifier, options ->
            val value = currentMount.value
            val adapter = currentPlatform.value
            if (adapter != null) adapter.content(value.snapshot.media, modifier, options)
            else value.mediaContent?.invoke(value.snapshot.media.copy(platform = value.snapshot.media.platform.copy(
                inputEnabled = value.snapshot.media.platform.inputEnabled && options.nativePointerEnabled)), modifier)
                ?: BasicText("当前平台尚未接入画面", modifier, style = TextStyle(color = Color.White))
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (loaded) {
            val keymap = rememberKeymapState(requireNotNull(profile), storage, profileId)
            if (phone) {
                PhoneRemoteScreen(remote, keymap, mediaContent = surface, onToast = { message = it }, guideSeen = guideSeen,
                    onGuideDone = {
                        scope.launch {
                            try {
                                withContext(Dispatchers.Default) { guideStore?.let { it.write(it.read() + GuideScreen.REMOTE.key) } }
                                guideSeen = true
                            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { message = "引导已关闭，已读记录保存失败，下次可重试" }
                        }
                    })
            } else io.github.chenming0v0.oreach.ui.desktop.RemoteWindow(remote, mediaContent = surface,
                onToast = { message = it }, keymap = keymap)
        } else {
            surface(Modifier.fillMaxSize(), RemoteSurfaceOptions(false, TouchMode.TOUCH, false, false, false))
            Column(Modifier.background(Color(0xDD000000)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BasicText(loadingError ?: "正在读取键位…", style = TextStyle(color = Color.White))
                if (loadingError != null) BasicText("重试读取", Modifier.clickable { retry++ }, style = TextStyle(color = Color.White))
                BasicText("停止远控", Modifier.clickable { bridge.submit(UiAction.Stop) }, style = TextStyle(color = Color.White))
            }
        }
        if (!snapshot.streaming && !snapshot.media.stopping && snapshot.media.notice == null) BasicText(
            snapshot.media.phase.label, Modifier.background(Color(0xCC000000)).padding(8.dp), style = TextStyle(color = Color.White))
        if (!presentation.pictureInPicture) message?.let { OreachToast(it) }
    }
    LaunchedEffect(presentation.presentationNotice) { presentation.presentationNotice?.let { message = it } }
    LaunchedEffect(message) { if (message != null) { delay(4_000); message = null } }
}
