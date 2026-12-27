// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.flow.MutableStateFlow

internal class AndroidPointerCaptureState {
    val state = MutableStateFlow<Boolean?>(null)
    private var owner: Any? = null

    @Synchronized fun claim(candidate: Any) {
        if (owner !== candidate) { owner = candidate; state.value = null }
    }
    @Synchronized fun update(candidate: Any, captured: Boolean?) {
        if (owner === candidate) state.value = captured
    }
    @Synchronized fun release(candidate: Any) {
        if (owner === candidate) { owner = null; state.value = null }
    }
}

@Composable
fun rememberAndroidRemotePlatform(port: AndroidMediaPort): UiRemotePlatform = remember(port) {
    val pointerCapture = AndroidPointerCaptureState()
    val physicalKeyboards = mutableStateOf<List<String>?>(null)
    UiRemotePlatform(
        content = { shared, modifier, options ->
            AndroidMediaContent(port, shared, modifier, options, pointerCapture) { physicalKeyboards.value = it }
        },
        presentation = { shared ->
            val local by port.coordinator.state.collectAsState()
            val pointerCaptured by pointerCapture.state.collectAsState()
            val pip by port.pip.state.collectAsState()
            val authorization by port.pipAuthorization.collectAsState()
            SideEffect {
                port.pip.dimensions(authorization, local.remoteWidth, local.remoteHeight)
                port.pip.update(shared)
            }
            if (local.authorization != shared.authorization) UiRemotePresentation()
            else {
                val size = local.remoteWidth?.let { w -> local.remoteHeight?.let { h -> UiRemoteSize(w, h) } }
                val input = local.input
                UiRemotePresentation(size = size, input = UiRemoteInputCapabilities(input.rawKeyboard, input.mouseButtons,
                    input.text, input.scroll, input.relativeMouse && size != null),
                    touchModeAvailable = size != null && (input.touch || input.absoluteMouse) && input.relativeMouse && input.mouseButtons,
                    rightButtonAvailable = size != null && input.mouseButtons && input.absoluteMouse,
                    pinchZoomAvailable = size != null,
                    displayOptionsAvailable = size != null,
                    pointerCaptured = pointerCaptured,
                    directImeAvailable = true,
                    physicalKeyboardNames = physicalKeyboards.value,
                    pictureInPicture = pip.active && pip.session?.authorization == shared.authorization && pip.session?.target == shared.target,
                    inputSuspended = pip.inputBlocked,
                    enterPip = port.pip.action(shared),
                    presentationNotice = pip.failure)
            }
        },
    )
}
