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
    pinchZoom: Boolean = false,
    pointerCaptureRequested: Boolean = false,
): RemoteSurfaceOptions = RemoteSurfaceOptions(
    nativePointerEnabled = state.canControl && !state.minimized && focused && !blocked && !pointerOwnedByKeymap,
    touchMode = state.touchMode,
    tabletMode = state.tabletMode && state.actions.tabletModeAvailable,
    rightButtonMode = state.rightButtonMode && state.actions.rightButtonAvailable,
    pinchZoom = pinchZoom && state.actions.pinchZoomAvailable && !state.minimized,
    independentPointerEnabled = state.canControl && !state.minimized && !blocked && !pointerOwnedByKeymap,
    pointerCaptureRequested = pointerCaptureRequested && state.canControl && !state.minimized && focused && !blocked,
    textInput = state.keyboardTab == RemoteKeyboardTab.IME && state.canControl && !state.minimized &&
        focused && !pointerOwnedByKeymap,
    relativeMouse = state.relativeMouse && state.canControl && !state.minimized && !blocked,
    textMode = state.textMode && state.canControl && !state.minimized && !blocked,
    systemKeys = state.systemKeys && state.canControl && !state.minimized && !blocked,
    displayMode = state.displayMode, avoidDisplayCutout = state.notchAdaptive,
)

@Composable
internal fun RemoteMediaSlot(
    options: RemoteSurfaceOptions,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
) {
    content(modifier, options)
}
