// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.ui.guide.GuideScreen
import io.github.chenming0v0.oreach.ui.keymap.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.time.TimeSource

@Composable
fun UiPhoneRemoteMount(mount: UiSessionMount) = FormalRemoteMount(mount, phone = true)
@Composable
fun UiDesktopRemoteMount(mount: UiSessionMount) = FormalRemoteMount(mount, phone = false)

private class RemoteFeedback(val text: String)
private class VolumeFeedback(val target: MediaTarget, val percent: Int)

@Composable
private fun FormalRemoteMount(mount: UiSessionMount, phone: Boolean) {
    val snapshot = mount.snapshot
    if (snapshot.mediaClientIsLocal) return
    val auth = snapshot.media.authorization
    if (!snapshot.liveClient && snapshot.remotePendingConnection != null) {
        PendingRemoteMount(mount, phone)
        return
    }
    if (auth == null || !snapshot.liveClient || snapshot.preview) { UiSessionSurface(mount); return }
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
    val haptic = LocalHapticFeedback.current
    var message by remember { mutableStateOf<RemoteFeedback?>(null) }
    var echo by remember { mutableStateOf<RemoteFeedback?>(null) }
    var pendingVolume by remember { mutableStateOf<VolumeFeedback?>(null) }
    fun showToast(text: String?) { if (!text.isNullOrBlank()) message = RemoteFeedback(text) }
    var inputRevision by remember { mutableStateOf(0) }
    val bridge = remember(mount.actions, auth.sessionId, auth.generation, mount.snapshot.media.target, inputRevision) {
        val target = mount.snapshot.media.target
        UiRemoteInputBridge(mount.actions, auth.sessionId, auth.generation, target, scope,
            { currentPresentation.value }, { showToast(it) }).also { bridge ->
            bridge.onResult = { action, result ->
                when {
                    action is UiAction.SelectRoute && result is UiResult.Completed -> showToast(result.message)
                    phone && target != null && action is UiAction.SetVolume && result is UiResult.Accepted -> {
                        pendingVolume = VolumeFeedback(target, action.percent)
                    }
                    phone && action is UiAction.SendInput && result is UiResult.Completed -> {
                        result.inputEcho?.let { echo = RemoteFeedback("已入队：$it") }
                    }
                    else -> Unit
                }
            }
        }
    }
    DisposableEffect(bridge) { onDispose { bridge.close() } }
    LaunchedEffect(pendingVolume) {
        val requested = pendingVolume ?: return@LaunchedEffect
        val media = withTimeoutOrNull(1_500L) {
            mount.actions.state.first { value ->
                val current = value.media
                current.target != requested.target || !current.canPresent || !current.platform.volumeAvailable ||
                    current.stopping || current.platform.volume == requested.percent
            }.media
        }
        if (media != null && media.target == requested.target && media.canPresent && !media.stopping &&
            media.platform.volumeAvailable && media.platform.volume == requested.percent) {
            showToast(if (requested.percent == 0) "已静音本机播放" else "已打开本机声音")
        }
        pendingVolume = null
    }
    var elapsed by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        snapshotFlow { currentMount.value.snapshot.streaming }.first { it }
        val clock = TimeSource.Monotonic.markNow()
        while (isActive) { delay(1_000); elapsed = clock.elapsedNow().inWholeSeconds }
    }
    val snapshot = mount.snapshot
    val keymapStorage = remember(runtime) { runtime?.let { SecretKeymapStorage(it.secrets) } }
    val profileId = if (phone) "phone" else "desktop"
    val permitted = snapshot.mode == UiSessionMode.Control && snapshot.media.canControl
    val canPresent = snapshot.media.canPresent
    val canSendInput = snapshot.media.target != null && presentation.input.any && snapshot.media.platform.inputAvailable
    val presentationInput: (RemoteInputEvent) -> Unit = remember(bridge) {
        { event ->
            val blocked = currentPresentation.value.inputSuspended || currentPresentation.value.pictureInPicture
            if (!blocked || event is RemoteInputEvent.Button && !event.down) bridge.input(event)
        }
    }
    val diagnostics = LocalUiDiagnostics.current
    val qualityEdits = remember { RemoteStreamEdits() }
    val media = snapshot.media
    val config = media.streamConfiguration
    LaunchedEffect(qualityEdits.revision, qualityEdits.applying, media.phase, media.target, canPresent, config.nextPreference.revision,
        config.startOptions, config.currentStream?.options, config.currentChange?.pending, config.currentStreamRetired) {
        if (mount.actions.inputBarrier != null) scope.launch {
            val current = currentMount.value
            qualityEdits.applyWhenReady(current.snapshot.media) { target, preference ->
                val result = current.actions.dispatch(UiAction.ChangeCurrentStreamConfiguration(target, preference))
                if (currentMount.value.snapshot.media.target == target) showToast(when (result) {
                    is UiResult.Completed -> result.message
                    is UiResult.Accepted -> result.message
                    is UiResult.Unavailable -> "偏好已保存。${result.reason}"
                })
            }
        }
    }
    val actions = RemoteSessionActions(
        stop = {
            diagnostics?.record("remote.stop_requested origin=controls")
            bridge.submit(UiAction.Stop)
        },
        input = presentationInput.takeIf { canSendInput },
        keyboardAvailable = presentation.input.keyboard,
        textAvailable = presentation.input.text,
        directImeAvailable = presentation.directImeAvailable,
        mouseButtonsAvailable = presentation.input.mouseButtons,
        wheelAvailable = presentation.input.scroll,
        submitTypedText = if (canSendInput && presentation.input.text) ({ value, onAccepted ->
            val current = currentPresentation.value
            if (current.inputSuspended || current.pictureInPicture) onAccepted(false) else bridge.submitText(value, onAccepted)
        }) else null,
        haptic = if (phone) ({ haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }) else null,
        setVolume = if (canPresent && snapshot.media.platform.volumeAvailable) ({ bridge.submit(UiAction.SetVolume(it)) }) else null,
        setInputEnabled = if (permitted && snapshot.media.platform.inputAvailable) ({ bridge.submit(UiAction.SetInputEnabled(it)) }) else null,
        setFullscreen = if (canPresent && snapshot.media.platform.fullscreenAvailable) ({ bridge.submit(UiAction.SetFullscreen(it)) }) else null,
        selectNextLine = { bridge.submit(UiAction.SelectRoute(it)) },
        saveNextStream = if (!snapshot.media.stopping && snapshot.media.streamConfiguration.capability.canConfigureNextStart) ({ value, onRejected ->
            scope.launch {
                val current = currentMount.value
                val active = current.snapshot.media.authorization
                if (active == null || active.sessionId != auth.sessionId || active.generation != auth.generation) {
                    onRejected()
                    return@launch
                }
                showToast(when (val result = current.actions.dispatch(UiAction.SaveNextStreamConfiguration(value))) {
                    is UiResult.Completed -> {
                        qualityEdits.saved(value.revision + 1)
                        if (current.snapshot.media.canPresent) null else "画质设置已保存"
                    }
                    is UiResult.Accepted -> result.message
                    is UiResult.Unavailable -> {
                        onRejected()
                        result.reason
                    }
                })
            }
            Unit
        }) else null,
        changeCurrentStream = if (canPresent && mount.actions.inputBarrier != null &&
            snapshot.media.streamConfiguration.currentStream?.options != null &&
            !snapshot.media.streamConfiguration.currentStreamRetired) ({ value ->
            qualityEdits.saved(value.revision)
        }) else null,
        changeDisplay = if (canPresent && snapshot.media.streamConfiguration.currentStream?.displays != null &&
            !snapshot.media.streamConfiguration.currentStreamRetired) ({ id ->
            val target = snapshot.media.target
            if (target != null) scope.launch {
                val current = currentMount.value
                if (current.snapshot.media.authorization != auth || current.snapshot.media.target != target) return@launch
                val result = current.actions.dispatch(UiAction.ChangeRemoteDisplay(target, id))
                if (currentMount.value.snapshot.media.target == target) showToast(when (result) {
                    is UiResult.Completed -> result.message
                    is UiResult.Accepted -> result.message
                    is UiResult.Unavailable -> result.reason
                })
            }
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
        displayOptionsAvailable = presentation.displayOptionsAvailable,
        touchModeAvailable = presentation.touchModeAvailable, tabletModeAvailable = false,
        rightButtonAvailable = presentation.rightButtonAvailable, pinchZoomAvailable = presentation.pinchZoomAvailable,
    )
    val info = snapshot.remoteInfo()
    val confirmed = presentation.withPresentation(snapshot.remoteRuntime(presentation, elapsed))
    val statistics = snapshot.remoteStatistics()
    val pointerAvailable = presentation.input.relativePointer && presentation.input.mouseButtons
    val remote = remember(runtime) {
        RemoteSessionState(info, actions, confirmed, statistics, saveStatsOpacity = { percent ->
            runtime?.scope?.launch {
                try { runtime.saveStatsOpacity(percent) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { showToast("统计不透明度已应用，本机保存失败") }
            }
        }).apply { if (phone) updateDefaultTouchMode(pointerAvailable) }
    }
    LaunchedEffect(remote) {
        try { remote.restoreStatsOpacity(runtime?.loadStatsOpacity()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { showToast("无法读取已保存的统计不透明度") }
    }
    SideEffect {
        remote.update(info, confirmed, statistics, actions)
        if (phone) remote.updateDefaultTouchMode(pointerAvailable)
    }
    val surface = remember {
        movableContentOf<Modifier, RemoteSurfaceOptions> { modifier, options ->
            val value = currentMount.value
            val adapter = currentPlatform.value
            Box(modifier) {
                if (adapter != null) adapter.content(value.snapshot.media, Modifier.fillMaxSize(), options)
                else value.mediaContent?.invoke(value.snapshot.media.copy(platform = value.snapshot.media.platform.copy(
                    inputEnabled = value.snapshot.media.platform.inputEnabled && options.nativePointerEnabled)), Modifier.fillMaxSize())
                    ?: BasicText("当前平台尚未接入画面", style = TextStyle(color = Color.White))
                if (phone && !value.snapshot.streaming && !value.snapshot.media.stopping && value.snapshot.media.notice == null)
                    RemoteConnectionProgress(value.snapshot.remoteInfo().name, value.snapshot.remoteConnectionStatus(),
                        onStop = value.onStop)
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        // 键位档案异步读取，读完再建状态；未读完时手机先用会话内键位，桌面暂不挂键位层。
        val keymapProfile by produceState<KeymapProfile?>(null, keymapStorage, profileId) {
            value = runCatching { withContext(Dispatchers.Default) { keymapStorage?.load(profileId) } }.getOrNull()
                ?: KeymapProfile()
        }
        val keymap = keymapProfile?.let { rememberKeymapState(it, keymapStorage, profileId) }
        if (phone) {
            PhoneRemoteScreen(remote, keymap ?: remember { KeymapState(sessionOnly = true) }, mediaContent = surface, onToast = { showToast(it) },
                guideSeen = mount.guideRegistry?.isSeen(GuideScreen.REMOTE) != false,
                guideReady = snapshot.streaming && mount.guideUnobstructed,
                onGuideShown = {
                    runCatching { mount.guideRegistry?.markSeen(listOf(GuideScreen.REMOTE)) }
                        .onFailure { showToast("操控指南已读记录保存失败") }
                })
        } else io.github.chenming0v0.oreach.ui.desktop.RemoteWindow(
            remote, mediaContent = surface, windowMaximized = presentation.windowMaximized, onToast = { showToast(it) },
            keymap = keymap, connectionStatus = if (snapshot.streaming) null else snapshot.remoteConnectionStatus(),
        )

        if (!presentation.pictureInPicture) {
            message?.let { OreachToast(it.text, Modifier.align(Alignment.BottomCenter), if (phone) 100.dp else 36.dp) }
            echo?.let { OreachToast(it.text, Modifier.align(Alignment.TopCenter).padding(top = 14.dp), bottom = 0.dp) }
        }
    }
    LaunchedEffect(presentation.presentationNotice) { showToast(presentation.presentationNotice) }
    LaunchedEffect(message) { if (message != null) { delay(2_400); message = null } }
    LaunchedEffect(echo) { if (echo != null) { delay(1_500); echo = null } }
}
