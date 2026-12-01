// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

/** 桌面端入口：深色/浅色主题由设置页里的外观选项驱动。 */
@Composable
fun DesktopRoot() {
    val model = remember { DesktopModel() }
    OreachTheme(dark = model.dark) {
        DesktopApp(model)
    }
}
