// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.chenming0v0.oreach.ui.desktop.DIconButton
import io.github.chenming0v0.oreach.ui.desktop.PopoverItem
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

internal object FavoriteMenuPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val y = if (anchorBounds.bottom <= maxY) anchorBounds.bottom else anchorBounds.top - popupContentSize.height
        return IntOffset(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }
}

@Composable
internal fun FavoriteMenu(key: String, edit: () -> Unit, remove: () -> Unit) {
    var expanded by remember(key) { mutableStateOf(false) }
    Box {
        DIconButton("more", onClick = { expanded = true }, iconSize = 19.dp, label = "更多操作")
        if (expanded) Popup(popupPositionProvider = FavoriteMenuPosition, onDismissRequest = { expanded = false },
            properties = PopupProperties(focusable = true)) {
            val colors = OreachTheme.colors
            val shape = RoundedCornerShape(10.dp)
            Column(Modifier.padding(6.dp).width(154.dp).shadow(6.dp, shape).background(colors.dialog, shape)
                .border(1.dp, colors.divider, shape).padding(4.dp)) {
                PopoverItem("pencil", "编辑") { expanded = false; edit() }
                PopoverItem("trash", "删除设备", danger = true) { expanded = false; remove() }
            }
        }
    }
}
