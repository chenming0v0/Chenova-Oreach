// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** visible=false 后保留组合到离场完成；页面宿主应在 onHidden 中移除条目。 */
@Composable
fun PrototypeModal(
    visible: Boolean,
    onDismiss: () -> Unit,
    onHidden: () -> Unit = {},
    wide: Boolean = false,
    desktop: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = OreachTheme.colors
    val reduced = LocalPrototypeMotion.current.reduced
    val state = remember { MutableTransitionState(false) }
    state.targetState = visible
    var shown by remember { mutableStateOf(visible) }
    val hidden by rememberUpdatedState(onHidden)
    LaunchedEffect(visible, state.isIdle, state.currentState) {
        if (visible) shown = true
        if (shown && state.isIdle && !state.currentState && !state.targetState) {
            shown = false
            hidden()
        }
    }
    val density = LocalDensity.current
    val rise = with(density) { 46.dp.roundToPx() }
    val sink = with(density) { 18.dp.roundToPx() }
    val enterMs = if (reduced) 1 else if (desktop) OreachMotion.dialogMs else OreachMotion.sheetMs
    val exitMs = if (reduced) 1 else OreachMotion.exitMs
    AnimatedVisibility(
        visibleState = state,
        modifier = Modifier.fillMaxSize(),
        enter = fadeIn(tween(if (reduced) 1 else OreachMotion.scrimMs, easing = OreachMotion.out)),
        exit = fadeOut(tween(exitMs, easing = OreachMotion.out)),
    ) {
        val dialogMotion = Modifier.animateEnterExit(
            enter = fadeIn(tween(enterMs, easing = OreachMotion.spring)) +
                if (desktop) scaleIn(tween(enterMs, easing = OreachMotion.spring), initialScale = .94f)
                else slideInVertically(tween(enterMs, easing = OreachMotion.spring)) { rise },
            exit = fadeOut(tween(exitMs, easing = OreachMotion.inOut)) +
                slideOutVertically(tween(exitMs, easing = OreachMotion.inOut)) { sink } +
                scaleOut(tween(exitMs, easing = OreachMotion.inOut), targetScale = .97f),
        )
        BoxWithConstraints(
            Modifier.fillMaxSize().background(c.scrim)
                .then(if (visible) Modifier else Modifier.pointerInput(Unit) {
                    // 与原型 leaving 的 pointer-events:none 一致，离场期间阻止重复操作。
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                })
                .clickable(remember { MutableInteractionSource() }, null, enabled = visible, onClick = onDismiss)
                .padding(start = if (desktop) 24.dp else 12.dp, end = if (desktop) 24.dp else 12.dp,
                    top = if (desktop) 24.dp else 12.dp, bottom = if (desktop) 24.dp else 18.dp),
            contentAlignment = if (desktop) Alignment.Center else Alignment.BottomCenter,
        ) {
            Column(
                dialogMotion.widthIn(max = if (wide) 460.dp else 420.dp).fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .shadow(30.dp, dialogShape()).clip(dialogShape()).background(c.dialog)
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .padding(top = 24.dp, bottom = 20.dp),
                content = content,
            )
        }
    }
}
