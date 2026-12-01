// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 辰夕易达界面令牌，取值逐项对齐原型 css/tokens.css。 */
data class OreachColors(
    val stageBg: Color,
    val stageInk: Color,
    val stagePanel: Color,
    val stageLine: Color,
    val bg: Color,
    val surface: Color,
    val surfacePressed: Color,
    val surface2: Color,
    val surface3: Color,
    val dialog: Color,
    val dialogPressed: Color,
    val nav: Color,
    val scrim: Color,
    val onSurface: Color,
    val onSurface2: Color,
    val onSurface3: Color,
    val divider: Color,
    val primary: Color,
    val primaryPress: Color,
    val primaryWeak: Color,
    val primaryDisabled: Color,
    val onPrimary: Color,
    val good: Color,
    val fair: Color,
    val poor: Color,
    val off: Color,
    val srcOfficial: Color,
    val srcServer: Color,
    val srcTs: Color,
    val isDark: Boolean,
)

val OreachDarkColors = OreachColors(
    stageBg = Color(0xFF0E0F12),
    stageInk = Color(0xFFC9CCD3),
    stagePanel = Color(0xFF17191E),
    stageLine = Color(0x14FFFFFF),
    bg = Color(0xFF000000),
    surface = Color(0xFF242424),
    surfacePressed = Color(0xFF2F2F2F),
    surface2 = Color(0xFF2E2E2E),
    surface3 = Color(0xFF3B3B3B),
    dialog = Color(0xFF2A2A2A),
    dialogPressed = Color(0x0DFFFFFF),
    nav = Color(0xEB141414),
    scrim = Color(0x94000000),
    onSurface = Color(0xFFF2F2F2),
    onSurface2 = Color(0xFF8F8F8F),
    onSurface3 = Color(0xFF5C5C5C),
    divider = Color(0x12FFFFFF),
    primary = Color(0xFF3482FF),
    primaryPress = Color(0xFF2A6FE0),
    primaryWeak = Color(0x2E3482FF),
    primaryDisabled = Color(0x573482FF),
    onPrimary = Color(0xFFFFFFFF),
    good = Color(0xFF2FC46B),
    fair = Color(0xFFFFA31A),
    poor = Color(0xFFFF5147),
    off = Color(0xFF6B6B6B),
    srcOfficial = Color(0xFF3482FF),
    srcServer = Color(0xFF1FB57A),
    srcTs = Color(0xFF8B6CFF),
    isDark = true,
)

val OreachLightColors = OreachColors(
    stageBg = Color(0xFFDFE3EA),
    stageInk = Color(0xFF3B404A),
    stagePanel = Color(0xFFF7F8FA),
    stageLine = Color(0x14000000),
    bg = Color(0xFFF3F5F8),
    surface = Color(0xFFFFFFFF),
    surfacePressed = Color(0xFFEEF0F3),
    surface2 = Color(0xFFF2F3F5),
    surface3 = Color(0xFFE6E8EB),
    dialog = Color(0xFFFFFFFF),
    dialogPressed = Color(0x0A000000),
    nav = Color(0xF0FAFBFC),
    scrim = Color(0x57000000),
    onSurface = Color(0xFF1A1A1A),
    onSurface2 = Color(0xFF8A8F99),
    onSurface3 = Color(0xFFB8BCC4),
    divider = Color(0x0F000000),
    primary = Color(0xFF3482FF),
    primaryPress = Color(0xFF2A6FE0),
    primaryWeak = Color(0x1F3482FF),
    primaryDisabled = Color(0xFFB4CDF9),
    onPrimary = Color(0xFFFFFFFF),
    good = Color(0xFF2FC46B),
    fair = Color(0xFFFFA31A),
    poor = Color(0xFFFF5147),
    off = Color(0xFFB0B4BB),
    srcOfficial = Color(0xFF3482FF),
    srcServer = Color(0xFF1FB57A),
    srcTs = Color(0xFF8B6CFF),
    isDark = false,
)

object OreachRadius {
    val card: Dp = 18.dp
    val dialog: Dp = 30.dp
    val button: Dp = 16.dp
    val input: Dp = 14.dp
}

object OreachSpace {
    val xxs: Dp = 4.dp
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 16.dp
    val lg: Dp = 24.dp
    val xl: Dp = 32.dp
}

object OreachMotion {
    val sink = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
    val rise = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)
    const val fastMs = 160
    const val baseMs = 240
    const val slowMs = 360
}

/** 原型字体栈在终端不可用，按字重给出等价层级。 */
class OreachType {
    val display = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 40.sp)
    val title = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp)
    val headline = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 24.sp)
    val body = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
    val label = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp)
    val caption = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
}

val LocalOreachColors = staticCompositionLocalOf { OreachDarkColors }
val LocalOreachType = staticCompositionLocalOf { OreachType() }

object OreachTheme {
    val colors: OreachColors
        @Composable get() = LocalOreachColors.current
    val type: OreachType
        @Composable get() = LocalOreachType.current
}

@Composable
fun OreachTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalOreachColors provides if (dark) OreachDarkColors else OreachLightColors,
        LocalOreachType provides OreachType(),
        content = content,
    )
}

fun cardShape(): RoundedCornerShape = RoundedCornerShape(OreachRadius.card)
fun dialogShape(): RoundedCornerShape = RoundedCornerShape(OreachRadius.dialog)
fun buttonShape(): RoundedCornerShape = RoundedCornerShape(OreachRadius.button)
