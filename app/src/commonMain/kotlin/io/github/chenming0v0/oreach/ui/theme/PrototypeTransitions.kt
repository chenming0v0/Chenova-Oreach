// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer

/** 页面项与列表项错峰不同；页面所属组以同一个导航 key 控制重播。 */
enum class PrototypeEnter { Page, ListItem, Push, Back, DialogItem, Popup, Rail, Bottom, Window, Pop }

fun Modifier.prototypeEnter(index: Int = 0, kind: PrototypeEnter = PrototypeEnter.Page, sequenceKey: Any? = Unit): Modifier = composed {
    val reduced = LocalPrototypeMotion.current.reduced
    val value = remember(sequenceKey) { Animatable(if (reduced) 1f else 0f) }
    val duration = when (kind) {
        PrototypeEnter.Page -> OreachMotion.pageMs
        PrototypeEnter.ListItem, PrototypeEnter.Push, PrototypeEnter.Back -> OreachMotion.detailMs
        PrototypeEnter.DialogItem -> OreachMotion.dialogItemMs
        PrototypeEnter.Popup -> OreachMotion.popupMs
        PrototypeEnter.Rail, PrototypeEnter.Bottom, PrototypeEnter.Window, PrototypeEnter.Pop -> OreachMotion.detailMs
    }
    val delay = when (kind) {
        PrototypeEnter.Page -> index * OreachMotion.pageStaggerMs
        PrototypeEnter.ListItem -> listOf(0, 60, 110, 160, 200)[index.coerceIn(0, 4)]
        PrototypeEnter.Push, PrototypeEnter.Back -> index * OreachMotion.detailStaggerMs
        PrototypeEnter.DialogItem -> index.coerceIn(0, 5) * OreachMotion.dialogStaggerMs
        PrototypeEnter.Popup, PrototypeEnter.Rail, PrototypeEnter.Bottom, PrototypeEnter.Window, PrototypeEnter.Pop -> 0
    }
    LaunchedEffect(value, reduced) {
        if (reduced) value.snapTo(1f)
        else value.animateTo(1f, tween(duration, delay.coerceAtLeast(0), OreachMotion.spring))
    }
    graphicsLayer {
        val progress = value.value
        alpha = progress.coerceIn(0f, 1f)
        translationX = when (kind) {
            PrototypeEnter.Push -> 48f * density * (1f - progress)
            PrototypeEnter.Back -> -40f * density * (1f - progress)
            PrototypeEnter.Rail -> size.width * (1f - progress)
            else -> 0f
        }
        translationY = when (kind) {
            PrototypeEnter.Page, PrototypeEnter.ListItem, PrototypeEnter.DialogItem -> 16f * density * (1f - progress)
            PrototypeEnter.Bottom -> size.height * (1f - progress)
            else -> 0f
        }
        val initial = when (kind) {
            PrototypeEnter.Popup, PrototypeEnter.Window -> .94f
            PrototypeEnter.Pop -> .72f
            PrototypeEnter.Push, PrototypeEnter.Back, PrototypeEnter.Rail, PrototypeEnter.Bottom -> 1f
            else -> .985f
        }
        scaleX = initial + (1f - initial) * progress
        scaleY = scaleX
        if (kind == PrototypeEnter.Popup) transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0f)
    }
}

fun Modifier.prototypePress(source: InteractionSource, enabled: Boolean = true, scale: Float = OreachMotion.pressScale): Modifier = composed {
    val pressed by source.collectIsPressedAsState()
    val reduced = LocalPrototypeMotion.current.reduced
    val value by animateFloatAsState(
        if (pressed && enabled) scale else 1f,
        tween(if (reduced) 1 else if (pressed) OreachMotion.pressMs else OreachMotion.releaseMs, easing = OreachMotion.spring),
        label = "prototype-press",
    )
    graphicsLayer { scaleX = value; scaleY = value }
}
