// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.github.chenming0v0.oreach.android.media.client.observePhysicalKeyboards
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import io.github.chenming0v0.oreach.android.media.client.ClientInputMapper
import io.github.chenming0v0.oreach.android.media.client.ClientSurfaceLifecycle
import io.github.chenming0v0.oreach.android.media.client.DEFAULT_VIDEO_HORIZONTAL_OFFSET_PX
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaUiState as SharedMediaState

/** 按authorization挂载；不能等target，因为client.start正在等待此Surface。 */
@Composable
fun AndroidMediaContent(port: AndroidMediaPort, shared: SharedMediaState, modifier: Modifier) =
    AndroidMediaContent(port, shared, modifier, null)

/** 正式根使用options；三参数入口继续服务原有媒体测试。禁输入仅释放mapper，不移除画面。 */
@Composable
fun AndroidMediaContent(port: AndroidMediaPort, shared: SharedMediaState, modifier: Modifier,
    options: io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions?) =
    AndroidMediaContent(port, shared, modifier, options, null)

@Composable
internal fun AndroidMediaContent(port: AndroidMediaPort, shared: SharedMediaState, modifier: Modifier,
    options: io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions?, captureState: AndroidPointerCaptureState?,
    onKeyboardsChanged: (List<String>) -> Unit = {}) {
    val local by port.coordinator.state.collectAsState()
    val pip by port.pip.state.collectAsState()
    val auth = shared.authorization ?: return
    if (auth.role != MediaRole.Client || local.authorization != auth) return
    key(auth.sessionId, auth.generation) {
        val captureOwner = remember { Any() }
        val context = LocalContext.current
        val mapper = remember(port) { ClientInputMapper(port.coordinator::enqueueInput) }
        DisposableEffect(context, mapper) {
            val unregister = observePhysicalKeyboards(context, mapper, onKeyboardsChanged)
            onDispose { unregister() }
        }
        DisposableEffect(captureState, captureOwner) {
            captureState?.claim(captureOwner)
            onDispose { captureState?.release(captureOwner); port.pipSurface.unbind(captureOwner) }
        }
        AndroidView(modifier = modifier, factory = { context ->
            val lifecycle = ClientSurfaceLifecycle(ClientSurfaceOwner(port.coordinator, auth), port.coordinator.scope)
            AndroidMediaView(context, lifecycle::created, lifecycle::destroyed,
                mapper, captureState = { _, state ->
                    captureState?.update(captureOwner, state)
                }).apply { contentDescription = "media-surface" }
        }, update = { view ->
            captureState?.claim(captureOwner)
            port.pipSurface.bind(auth, captureOwner, view)
            view.onVideoBoundsChanged = options?.onVideoBoundsChanged
            view.input.capabilities = local.input
            val width = local.remoteWidth
            val height = local.remoteHeight
            if (width != null && height != null) view.videoGeometry(local.videoWidth ?: width, local.videoHeight ?: height, width, height)
            val directText = options?.textInput == true && local.input.text
            val horizontalOffsetPx = if (pip.active) 0 else DEFAULT_VIDEO_HORIZONTAL_OFFSET_PX
            if (options != null) {
                view.setDisplayOptions(if (pip.active) io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FIT else options.displayMode,
                    options.avoidDisplayCutout && !pip.active, horizontalOffsetPx)
                val mode = if (options.touchMode == io.github.chenming0v0.oreach.ui.session.TouchMode.TOUCH)
                    ClientInputMapper.TouchMode.DIRECT else ClientInputMapper.TouchMode.TRACKPAD
                view.setTouchMode(mode, pinchZoom = options.pinchZoom && !pip.active)
                view.input.rightButtonMode = options.rightButtonMode
            } else {
                view.setDisplayOptions(io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FIT, !pip.active, horizontalOffsetPx)
                view.setTouchMode(ClientInputMapper.TouchMode.DIRECT, pinchZoom = false)
                view.input.rightButtonMode = false
            }
            val allowed = !pip.inputBlocked && local.phase == "streaming" && shared.platform.inputEnabled && shared.canControl
            val pointerReady = allowed && (options == null || width != null && height != null)
            val pointerActive = pointerReady && (options == null || options.nativePointerEnabled || options.pointerCaptureRequested)
            val keyboardActive = allowed && local.input.rawKeyboard && options?.nativeKeyboardEnabled != false
            val textActive = allowed && directText
            view.input.nativePointerEnabled = pointerReady && options?.nativePointerEnabled != false
            view.input.session(local.mediaId, local.generation, pointerActive || keyboardActive || textActive)
            view.setDirectTextInput(textActive, options?.imeShowRequest ?: 0)
            view.setPhysicalKeyboardActive(keyboardActive)
            view.setPointerCaptureRequested(pointerActive && local.input.relativeMouse && options?.pointerCaptureRequested == true)
            view.refreshPointerCaptureState()
        })
    }
}
