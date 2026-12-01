// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

internal fun Modifier.desktopAnchor(model: DesktopModel, kind: DesktopPopoverKind, deviceId: String? = null): Modifier = composed {
    val key = DesktopAnchorKey(kind, deviceId)
    DisposableEffect(model, key) {
        onDispose {
            model.anchors.remove(key)
            if (model.popover?.let { it.kind == kind && it.deviceId == deviceId } == true) model.popover = null
        }
    }
    onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInRoot()
        if (bounds.width > 0 && bounds.height > 0) model.anchors[key] = bounds
        else {
            model.anchors.remove(key)
            if (model.popover?.let { it.kind == kind && it.deviceId == deviceId } == true) model.popover = null
        }
    }
}
