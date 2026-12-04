// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.chenming0v0.oreach.ui.guide

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

@Stable
class GuideTargets {
    private val anchors = mutableStateMapOf<String, GuideAnchor>()

    internal fun put(id: String, anchor: GuideAnchor) { anchors[id] = anchor }

    internal fun remove(id: String, requester: BringIntoViewRequester) {
        if (anchors[id]?.requester === requester) anchors.remove(id)
    }

    internal operator fun get(id: String): GuideAnchor? = anchors[id]

    internal fun find(step: GuideStep): Pair<String, GuideAnchor>? =
        anchors[step.targetId]?.let { step.targetId to it }
            ?: step.alternatives.firstNotNullOfOrNull { option -> anchors[option.targetId]?.let { option.targetId to it } }
}

internal data class GuideAnchor(val requester: BringIntoViewRequester, val bounds: Rect?, val clipped: Boolean)

@Composable
fun Modifier.guideTarget(targets: GuideTargets, id: String): Modifier {
    val requester = remember(targets, id) { BringIntoViewRequester() }
    DisposableEffect(targets, id, requester) { onDispose { targets.remove(id, requester) } }
    return bringIntoViewRequester(requester).onGloballyPositioned { coords ->
        if (coords.size.width == 0 || coords.size.height == 0) {
            targets.remove(id, requester)
        } else {
            val bounds = coords.boundsInRoot().takeIf { it.width > 0f && it.height > 0f }
            val clipped = bounds == null || bounds.width + 1f < coords.size.width || bounds.height + 1f < coords.size.height
            targets.put(id, GuideAnchor(requester, bounds, clipped))
        }
    }
}
