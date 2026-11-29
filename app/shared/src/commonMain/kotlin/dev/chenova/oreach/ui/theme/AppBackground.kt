// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 应用背景：柔和蓝紫渐变 + 两团光晕，衬托磨砂卡片。 */
@Composable
fun AppBackground(content: @Composable BoxScope.() -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    val background = MiuixTheme.colorScheme.background
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(primary.copy(alpha = 0.12f), background, background),
                ),
            ),
    ) {
        Box(
            Modifier
                .size(360.dp)
                .offset(x = 200.dp, y = (-160).dp)
                .background(
                    Brush.radialGradient(
                        listOf(primary.copy(alpha = 0.18f), Color.Transparent),
                    ),
                    CircleShape,
                ),
        )
        Box(
            Modifier
                .size(300.dp)
                .align(Alignment.BottomStart)
                .offset(x = (-130).dp, y = 140.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xFF8A6BFF).copy(alpha = 0.14f), Color.Transparent),
                    ),
                    CircleShape,
                ),
        )
        content()
    }
}
