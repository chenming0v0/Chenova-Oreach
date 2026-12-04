// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

enum class Destination(val label: String) { Devices("我的设备"), Assistance("远程协助"), Servers("服务器"), Mine("我的") }

// 导航图标由简单矢量路径组成，避免依赖尚未发布的上游图标模块。
internal val navigationIcons: Map<Destination, ImageVector> = Destination.entries.associateWith { destination ->
    ImageVector.Builder(destination.name, 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
            when (destination) {
                Destination.Assistance -> {
                    moveTo(3f, 5f); lineTo(14f, 5f); lineTo(14f, 13f); lineTo(3f, 13f); close()
                    moveTo(10f, 11f); lineTo(21f, 11f); lineTo(21f, 19f); lineTo(10f, 19f); close()
                    moveTo(5f, 17f); lineTo(8f, 17f); moveTo(16f, 7f); lineTo(19f, 7f)
                }
                Destination.Devices -> {
                    moveTo(4f, 3f); lineTo(20f, 3f); lineTo(20f, 16f); lineTo(4f, 16f); close()
                    moveTo(12f, 16f); lineTo(12f, 21f); moveTo(7f, 21f); lineTo(17f, 21f)
                }
                Destination.Mine -> {
                    moveTo(8f, 3f); lineTo(16f, 3f); lineTo(16f, 11f); lineTo(8f, 11f); close()
                    moveTo(4f, 21f); lineTo(4f, 16f); lineTo(20f, 16f); lineTo(20f, 21f)
                }
                Destination.Servers -> {
                    moveTo(3f, 6f); lineTo(21f, 6f); moveTo(3f, 12f); lineTo(21f, 12f)
                    moveTo(3f, 18f); lineTo(21f, 18f); moveTo(8f, 3f); lineTo(8f, 9f)
                    moveTo(16f, 9f); lineTo(16f, 15f); moveTo(10f, 15f); lineTo(10f, 21f)
                }
            }
        }
    }.build()
}
