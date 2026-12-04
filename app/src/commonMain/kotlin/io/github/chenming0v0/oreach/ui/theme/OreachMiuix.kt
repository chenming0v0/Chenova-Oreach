// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.defaultTextStyles
import top.yukonga.miuix.kmp.theme.lightColorScheme

/** Miuix 0.9.4 的语义色角色映射；保留原型 token 的数值。 */
internal fun OreachColors.toMiuixColors(): Colors = (if (isDark) darkColorScheme() else lightColorScheme()).copy(
    primary = primary,
    onPrimary = onPrimary,
    primaryVariant = primaryWeak,
    onPrimaryVariant = primary,
    error = poor,
    onError = onPrimary,
    errorContainer = poor.copy(alpha = .16f),
    onErrorContainer = poor,
    disabledPrimary = primaryDisabled,
    disabledOnPrimary = onPrimary.copy(alpha = .72f),
    disabledPrimaryButton = primaryDisabled,
    disabledOnPrimaryButton = onPrimary.copy(alpha = .72f),
    disabledPrimarySlider = primaryDisabled,
    primaryContainer = primaryWeak,
    onPrimaryContainer = primary,
    secondary = surface3,
    onSecondary = onSurface,
    secondaryVariant = surface2,
    onSecondaryVariant = onSurface,
    disabledSecondary = surface3,
    disabledOnSecondary = onSurface3,
    disabledSecondaryVariant = surface2,
    disabledOnSecondaryVariant = onSurface3,
    secondaryContainer = surface2,
    onSecondaryContainer = onSurface2,
    secondaryContainerVariant = surface3,
    onSecondaryContainerVariant = onSurface2,
    tertiaryContainer = primaryWeak,
    onTertiaryContainer = primary,
    tertiaryContainerVariant = surface3,
    background = bg,
    onBackground = onSurface,
    onBackgroundVariant = onSurface2,
    surface = surface,
    onSurface = onSurface,
    surfaceVariant = surface2,
    onSurfaceSecondary = onSurface2,
    onSurfaceVariantSummary = onSurface2,
    onSurfaceVariantActions = onSurface2,
    disabledOnSurface = onSurface3,
    surfaceContainer = dialog,
    onSurfaceContainer = onSurface,
    onSurfaceContainerVariant = onSurface2,
    surfaceContainerHigh = surface2,
    onSurfaceContainerHigh = onSurface2,
    surfaceContainerHighest = surface3,
    onSurfaceContainerHighest = onSurface,
    outline = divider,
    dividerLine = divider,
    windowDimming = scrim,
    sliderKeyPoint = onSurface3,
    sliderKeyPointForeground = primary,
    sliderBackground = surface3,
)

internal fun OreachType.toMiuixTextStyles(): TextStyles = defaultTextStyles(
    main = headline,
    paragraph = body,
    body1 = body.copy(fontSize = 16.sp),
    body2 = body.copy(fontSize = 14.sp, lineHeight = 20.sp),
    button = body.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    footnote1 = label,
    footnote2 = caption,
    headline1 = headline,
    headline2 = headline.copy(fontSize = 16.sp),
    subtitle = label.copy(fontSize = 14.sp),
    title1 = display.copy(fontSize = 30.sp, lineHeight = 36.sp),
    title2 = title.copy(fontSize = 26.sp, lineHeight = 32.sp),
    title3 = title,
    title4 = headline.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
)

internal val LocalOreachPopupHost = staticCompositionLocalOf { false }

/** 每个窗口使用一个官方 Scaffold，以其局部状态容器隔离弹层。 */
@Composable
fun OreachPopupHost(content: @Composable () -> Unit) {
    if (LocalOreachPopupHost.current) {
        content()
    } else {
        CompositionLocalProvider(LocalOreachPopupHost provides true) {
            // Scaffold 默认包含 MiuixPopupHost，不再手动追加第二个宿主。
            // 系统安全区由手机/桌面 shell 处理，这里不重复加 padding。
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { content() }
        }
    }
}
