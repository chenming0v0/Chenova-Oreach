// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.ui.integration.*

@Composable
fun rememberAndroidRemotePlatform(port: AndroidMediaPort): UiRemotePlatform = remember(port) {
    UiRemotePlatform(
        content = { shared, modifier, options -> AndroidMediaContent(port, shared, modifier, options) },
        presentation = { shared ->
            val local by port.coordinator.state.collectAsState()
            if (local.authorization != shared.authorization) UiRemotePresentation()
            else {
                val size = local.remoteWidth?.let { w -> local.remoteHeight?.let { h -> UiRemoteSize(w, h) } }
                val input = local.input
                UiRemotePresentation(size = size, input = UiRemoteInputCapabilities(input.rawKeyboard, input.mouseButtons,
                    input.text, input.scroll, input.relativeMouse && size != null),
                    touchModeAvailable = size != null && (input.touch || input.absoluteMouse) && input.relativeMouse && input.mouseButtons,
                    rightButtonAvailable = size != null && input.mouseButtons && input.absoluteMouse,
                    // Android当前未请求真实鼠标捕获，不能启用依赖捕获的3D层。
                    pointerCaptured = null)
            }
        },
    )
}
