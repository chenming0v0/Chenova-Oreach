// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** 输入闸门与Surface显示分开：禁输入不移除或重建原生画面。 */
fun remoteSurfaceOptions(
    state: RemoteSessionState,
    focused: Boolean,
    blocked: Boolean = false,
    pointerOwnedByKeymap: Boolean = false,
    pointerCaptureRequested: Boolean = false,
    keyboardPanelOpen: Boolean = false,
): RemoteSurfaceOptions {
    val canSend = state.canControl && !state.minimized && !blocked
    val stageInput = canSend && !keyboardPanelOpen
    return RemoteSurfaceOptions(
        nativePointerEnabled = canSend && focused && !pointerOwnedByKeymap &&
            (!keyboardPanelOpen || state.touchMode == TouchMode.POINTER),
        nativeKeyboardEnabled = stageInput && focused,
        touchMode = state.touchMode,
        tabletMode = state.tabletMode && state.actions.tabletModeAvailable,
        rightButtonMode = state.rightButtonMode && state.actions.rightButtonAvailable,
        pinchZoom = state.touchMode == TouchMode.POINTER && state.actions.pinchZoomAvailable && !state.minimized,
        independentPointerEnabled = stageInput && !pointerOwnedByKeymap,
        pointerCaptureRequested = pointerCaptureRequested && stageInput && focused,
        textInput = canSend && focused && state.keyboardTab == RemoteKeyboardTab.IME &&
            state.actions.directImeAvailable && state.actions.textAvailable,
        imeShowRequest = state.imeShowRequest,
        relativeMouse = state.relativeMouse && stageInput,
        textMode = state.textMode && stageInput,
        systemKeys = state.systemKeys && stageInput,
        displayMode = state.displayMode, avoidDisplayCutout = state.notchAdaptive,
    )
}

@Composable
internal fun RemoteMediaSlot(
    options: RemoteSurfaceOptions,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
) {
    content(modifier, options)
}
