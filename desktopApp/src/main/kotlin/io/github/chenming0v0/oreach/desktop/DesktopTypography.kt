// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package io.github.chenming0v0.oreach.desktop

import androidx.compose.ui.text.font.FontFamily
import io.github.chenming0v0.oreach.ui.theme.OreachType
import java.awt.GraphicsEnvironment
import java.util.Locale

/** 与原型 tokens.css / components.css 相同的优先级，仅选已安装的系统字体。 */
internal fun desktopPrototypeTypography(
    installedFamilies: List<String> = GraphicsEnvironment.getLocalGraphicsEnvironment()
        .getAvailableFontFamilyNames(Locale.ENGLISH).toList(),
): OreachType {
    fun family(preferred: List<String>, fallback: FontFamily): FontFamily = preferred
        .firstNotNullOfOrNull { name -> installedFamilies.firstOrNull { it.equals(name, ignoreCase = true) } }
        ?.let { FontFamily(it) } ?: fallback
    return OreachType(
        fontFamily = family(listOf("MiSans", "MiSans VF", "HarmonyOS Sans SC", "PingFang SC", "Microsoft YaHei UI", "Microsoft YaHei"), FontFamily.SansSerif),
        monospace = family(listOf("JetBrains Mono", "Cascadia Mono", "Consolas"), FontFamily.Monospace),
    )
}
