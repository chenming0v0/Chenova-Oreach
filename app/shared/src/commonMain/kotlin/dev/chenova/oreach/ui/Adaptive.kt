// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

/** 宽屏判定：>=840dp，或 >=600dp 且接近横屏。宽屏用侧边导航栏。 */
@Composable
fun isWideScreen(): Boolean {
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    return remember(windowInfo, density) {
        derivedStateOf {
            val size = windowInfo.containerSize
            if (size.width <= 0) {
                false
            } else {
                with(density) {
                    val width = size.width.toDp()
                    val height = size.height.toDp()
                    width >= 840.dp || (width >= 600.dp && height / width < 1.2f)
                }
            }
        }
    }.value
}
