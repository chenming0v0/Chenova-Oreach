// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** 模糊只作用于独立背景层；不支持模糊的平台保留渐变及半透明底色。 */
@Composable
internal fun FeatureCard(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalTokens.current
    Card(
        modifier = Modifier.fillMaxWidth().border(1.dp, colors.edge, RoundedCornerShape(ComponentTokens.cardRadius)),
        cornerRadius = ComponentTokens.cardRadius, insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(color = colors.card.copy(alpha = 0.96f), contentColor = colors.text),
        pressFeedbackType = PressFeedbackType.Sink, onClick = onClick,
    ) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.matchParentSize().blur(ComponentTokens.backgroundBlur)
                .background(Brush.linearGradient(listOf(colors.gradientStart, colors.gradientEnd))))
            Column(Modifier.fillMaxWidth().heightIn(min = ComponentTokens.touchTarget).padding(ComponentTokens.cardPadding),
                verticalArrangement = Arrangement.spacedBy(ComponentTokens.itemGap), content = content)
        }
    }
}
