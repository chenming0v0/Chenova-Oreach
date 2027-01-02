// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.theme.LocalOreachType
import io.github.chenming0v0.oreach.ui.theme.OreachTheme as SharedOreachTheme
import io.github.chenming0v0.oreach.ui.theme.toMiuixTextStyles
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

// 基础层：颜色与尺寸的唯一原始值。
private object Primitive {
    val black = Color(0xFF101116)
    val charcoal = Color(0xFF21232C)
    val white = Color(0xFFF3F4FA)
    val mist = Color(0xFFF0F2F8)
    val gray = Color(0xFFB3B7C9)
    val ink = Color(0xFF262A3A)
    val slate = Color(0xFF62697E)
    val paper = Color.White
    val blue = Color(0xFF6C9FFF)
    val lightBlue = Color(0xFF2867D8)
    val violet = Color(0xFF8971E9)
    val space16 = 16.dp
    val space24 = 24.dp
}

// 语义层：按明暗主题映射用途。
internal data class SemanticTokens(val background: Color, val card: Color, val text: Color, val muted: Color, val accent: Color) {
    val gradientStart: Color get() = accent.copy(alpha = 0.22f)
    val gradientEnd: Color get() = Primitive.violet.copy(alpha = 0.20f)
    val edge: Color get() = text.copy(alpha = 0.09f)
}
private fun semantic(dark: Boolean) = if (dark) SemanticTokens(Primitive.black, Primitive.charcoal, Primitive.white, Primitive.gray, Primitive.blue)
    else SemanticTokens(Primitive.mist, Primitive.paper, Primitive.ink, Primitive.slate, Primitive.lightBlue)

// 组件层：页面和卡片只依赖用途与组件参数。
internal object ComponentTokens {
    val cardRadius = Primitive.space24
    val pageGap = Primitive.space24
    val cardPadding = Primitive.space24
    val itemGap = Primitive.space16
    val touchTarget = 48.dp
    val backgroundBlur = 28.dp
}
internal val LocalTokens = staticCompositionLocalOf { semantic(true) }

@Composable
internal fun OreachTheme(dark: Boolean, content: @Composable () -> Unit) {
    val tokens = semantic(dark)
    val colors = if (dark) darkColorScheme(
        primary = tokens.accent, onPrimary = if (dark) Primitive.ink else Primitive.paper, background = tokens.background, surface = tokens.background,
        onBackground = tokens.text, onSurface = tokens.text, surfaceContainer = tokens.card,
        onSurfaceContainer = tokens.text, surfaceVariant = tokens.card, onSurfaceVariantSummary = tokens.muted,
    ) else lightColorScheme(
        primary = tokens.accent, onPrimary = if (dark) Primitive.ink else Primitive.paper, background = tokens.background, surface = tokens.background,
        onBackground = tokens.text, onSurface = tokens.text, surfaceContainer = tokens.card,
        onSurfaceContainer = tokens.text, surfaceVariant = tokens.card, onSurfaceVariantSummary = tokens.muted,
    )
    val type = SharedOreachTheme.type
    val styles = remember(type) { type.toMiuixTextStyles() }
    CompositionLocalProvider(LocalTokens provides tokens, LocalOreachType provides type) {
        MiuixTheme(colors = colors, textStyles = styles, content = content)
    }
}
