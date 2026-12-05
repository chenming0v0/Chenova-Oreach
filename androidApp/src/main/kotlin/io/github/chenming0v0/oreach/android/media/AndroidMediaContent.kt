// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import io.github.chenming0v0.oreach.android.media.client.ClientInputMapper
import io.github.chenming0v0.oreach.android.media.client.ClientSurfaceLifecycle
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
    options: io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions?, captureState: AndroidPointerCaptureState?) {
    val local by port.coordinator.state.collectAsState()
    val pip by port.pip.state.collectAsState()
    val auth = shared.authorization ?: return
    if (auth.role != MediaRole.Client || local.authorization != auth) return
    key(auth.sessionId, auth.generation) {
        val captureOwner = remember { Any() }
        DisposableEffect(captureState, captureOwner) {
            captureState?.claim(captureOwner)
            onDispose { captureState?.release(captureOwner); port.pipSurface.unbind(captureOwner) }
        }
        AndroidView(modifier = modifier, factory = { context ->
            val lifecycle = ClientSurfaceLifecycle(ClientSurfaceOwner(port.coordinator, auth), port.coordinator.scope)
            AndroidMediaView(context, lifecycle::created, lifecycle::destroyed,
                ClientInputMapper(port.coordinator::enqueueInput), captureState = { _, state ->
                    captureState?.update(captureOwner, state)
                }).apply { contentDescription = "media-surface" }
        }, update = { view ->
            captureState?.claim(captureOwner)
            port.pipSurface.bind(auth, captureOwner, view)
            view.input.capabilities = local.input
            val width = local.remoteWidth
            val height = local.remoteHeight
            if (width != null && height != null) view.videoGeometry(local.videoWidth ?: width, local.videoHeight ?: height, width, height)
            val directText = options?.textInput == true && local.input.text
            if (options != null) {
                view.setDisplayOptions(if (pip.active) io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FIT else options.displayMode,
                    options.avoidDisplayCutout && !pip.active)
                view.setPinchZoomEnabled(options.pinchZoom && !pip.active)
                view.input.nativePointerEnabled = options.nativePointerEnabled
                view.input.touchMode = if (options.touchMode == io.github.chenming0v0.oreach.ui.session.TouchMode.TOUCH)
                    ClientInputMapper.TouchMode.DIRECT else ClientInputMapper.TouchMode.TRACKPAD
                view.input.rightButtonMode = options.rightButtonMode
            } else {
                view.setDisplayOptions(io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FIT, true)
                view.setPinchZoomEnabled(false)
                view.input.nativePointerEnabled = true
                view.input.rightButtonMode = false
            }
            val inputActive = !pip.inputBlocked && local.phase == "streaming" && shared.platform.inputEnabled && shared.canControl &&
                (options == null || width != null && height != null) &&
                (options == null || options.nativePointerEnabled || options.pointerCaptureRequested)
            // 输入法页只放行文本/按键，指针仍由nativePointerEnabled关闭。
            val textActive = directText && !pip.inputBlocked && local.phase == "streaming" &&
                shared.platform.inputEnabled && shared.canControl
            view.input.session(local.mediaId, local.generation, inputActive || textActive)
            view.setDirectTextInput(textActive)
            view.setPointerCaptureRequested(inputActive && local.input.relativeMouse && options?.pointerCaptureRequested == true)
            view.refreshPointerCaptureState()
        })
    }
}
