// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 磨砂卡片：半透明表面 + 细描边，叠加在渐变背景上形成玻璃质感。
 *
 * Compose 没有跨平台的背景模糊，这里用半透明 + 描边近似；后续 Android 12+
 * 可在背景层加 RenderEffect。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val base = modifier
        .fillMaxWidth()
        .clip(shape)
        .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.78f))
        .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.45f), shape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Column(base) { content() }
}
