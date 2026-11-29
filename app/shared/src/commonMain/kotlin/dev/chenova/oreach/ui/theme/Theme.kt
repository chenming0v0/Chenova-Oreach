// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/** 品牌主色：蓝。 */
private val BrandBlue = Color(0xFF3482FF)

/** 应用主题：跟随系统亮暗，品牌色作为动态色种子。 */
@Composable
fun MoFoTheme(content: @Composable () -> Unit) {
    val controller = remember {
        ThemeController(
            colorSchemeMode = ColorSchemeMode.System,
            keyColor = BrandBlue,
        )
    }
    MiuixTheme(controller = controller, content = content)
}
