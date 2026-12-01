// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
    options: io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions?) {
    val local by port.coordinator.state.collectAsState()
    val auth = shared.authorization ?: return
    if (auth.role != MediaRole.Client || local.authorization != auth) return
    key(auth.sessionId, auth.generation) {
        AndroidView(modifier = modifier, factory = { context ->
            AndroidMediaView(context, ClientSurfaceLifecycle(ClientSurfaceOwner(port.coordinator, auth), port.coordinator.scope),
                ClientInputMapper(port.coordinator::enqueueInput)).apply { contentDescription = "media-surface" }
        }, update = { view ->
            view.input.capabilities = local.input
            val width = local.remoteWidth
            val height = local.remoteHeight
            if (width != null && height != null) view.videoGeometry(width, height)
            if (options != null) {
                view.input.touchMode = if (options.touchMode == io.github.chenming0v0.oreach.ui.session.TouchMode.TOUCH)
                    ClientInputMapper.TouchMode.DIRECT else ClientInputMapper.TouchMode.TRACKPAD
                view.input.rightButtonMode = options.rightButtonMode
            }
            view.input.session(local.mediaId, local.generation, local.phase == "streaming" && shared.platform.inputEnabled &&
                !shared.viewOnly && (options?.nativePointerEnabled != false) &&
                (options == null || width != null && height != null))
        })
    }
}
