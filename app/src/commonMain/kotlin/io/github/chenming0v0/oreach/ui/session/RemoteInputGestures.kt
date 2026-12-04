// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo

/** 按压和抬起成对；移出、手势取消、节点移除均执行finally。 */
internal fun Modifier.remotePress(
    input: RemoteInputController,
    buttons: List<RemoteButton>,
    onPressed: () -> Unit = {},
    onReleased: () -> Unit = {},
): Modifier = pointerInput(input, buttons, input.enabled) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        val owner = Any()
        try {
            input.press(owner, buttons)
            if (input.enabled) onPressed()
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                change.consume()
                if (!change.pressed || change.position.x !in 0f..size.width.toFloat() ||
                    change.position.y !in 0f..size.height.toFloat()) break
            }
        } finally {
            input.release(owner)
            onReleased()
        }
    }
}

@Composable
internal fun rememberRemoteInput(state: RemoteSessionState, blocked: () -> Boolean): RemoteInputController {
    val window = LocalWindowInfo.current
    val block = rememberUpdatedState(blocked)
    val sink = state.actions.input
    val input = remember(state, sink) {
        RemoteInputController({ state.canControl && !state.minimized && !block.value() && window.isWindowFocused && sink != null }) { sink?.invoke(it) }
    }
    LaunchedEffect(input, input.enabled) { if (!input.enabled) input.releaseAll() }
    DisposableEffect(input) { onDispose { input.releaseAll() } }
    return input
}
