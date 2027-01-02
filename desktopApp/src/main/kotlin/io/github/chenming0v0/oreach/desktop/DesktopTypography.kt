// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package io.github.chenming0v0.oreach.desktop

import androidx.compose.ui.text.font.FontFamily
import java.awt.GraphicsEnvironment
import java.util.Locale

/** 正文使用共享主题内置字体，只有等宽内容按 Windows 字体可用性选择。 */
internal fun desktopMonospace(
    installedFamilies: List<String> = GraphicsEnvironment.getLocalGraphicsEnvironment()
        .getAvailableFontFamilyNames(Locale.ENGLISH).toList(),
): FontFamily = listOf("JetBrains Mono", "Cascadia Mono", "Consolas")
    .firstNotNullOfOrNull { name -> installedFamilies.firstOrNull { it.equals(name, ignoreCase = true) } }
    ?.let { FontFamily(it) } ?: FontFamily.Monospace
