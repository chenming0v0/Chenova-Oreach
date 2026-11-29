// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 极简内置图标集。
 *
 * miuix 0.9.4 只随 miuix-ui 提供 7 个 basic 图标，导航所需图标在这里用
 * ImageVector 直接构建，避免引入额外图标依赖。
 */
object AppIcons {
    val Home: ImageVector by lazy { build("Home") { homePath() } }
    val Server: ImageVector by lazy { build("Server") { serverPath() } }
    val Settings: ImageVector by lazy { build("Settings") { settingsPath() } }
    val Device: ImageVector by lazy { build("Device") { devicePath() } }
    val Plus: ImageVector by lazy { build("Plus") { plusPath() } }
    val Back: ImageVector by lazy { build("Back") { backPath() } }
}

private fun build(name: String, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero) { block() }
    }.build()

private fun PathBuilder.homePath() {
    moveTo(12f, 3f)
    lineTo(2f, 12.5f)
    lineTo(5f, 12.5f)
    lineTo(5f, 21f)
    lineTo(10f, 21f)
    lineTo(10f, 14.5f)
    lineTo(14f, 14.5f)
    lineTo(14f, 21f)
    lineTo(19f, 21f)
    lineTo(19f, 12.5f)
    lineTo(22f, 12.5f)
    close()
}

private fun PathBuilder.serverPath() {
    moveTo(3f, 4f)
    lineTo(21f, 4f)
    lineTo(21f, 10f)
    lineTo(3f, 10f)
    close()
    moveTo(3f, 14f)
    lineTo(21f, 14f)
    lineTo(21f, 20f)
    lineTo(3f, 20f)
    close()
}

private fun PathBuilder.settingsPath() {
    moveTo(3f, 5f)
    lineTo(21f, 5f)
    lineTo(21f, 7f)
    lineTo(3f, 7f)
    close()
    moveTo(3f, 11f)
    lineTo(21f, 11f)
    lineTo(21f, 13f)
    lineTo(3f, 13f)
    close()
    moveTo(3f, 17f)
    lineTo(21f, 17f)
    lineTo(21f, 19f)
    lineTo(3f, 19f)
    close()
}

private fun PathBuilder.devicePath() {
    moveTo(2f, 4f)
    lineTo(22f, 4f)
    lineTo(22f, 16f)
    lineTo(2f, 16f)
    close()
    moveTo(9f, 18f)
    lineTo(15f, 18f)
    lineTo(15f, 20f)
    lineTo(9f, 20f)
    close()
}

private fun PathBuilder.plusPath() {
    moveTo(11f, 4f)
    lineTo(13f, 4f)
    lineTo(13f, 20f)
    lineTo(11f, 20f)
    close()
    moveTo(4f, 11f)
    lineTo(20f, 11f)
    lineTo(20f, 13f)
    lineTo(4f, 13f)
    close()
}

private fun PathBuilder.backPath() {
    moveTo(20f, 11f)
    lineTo(7.8f, 11f)
    lineTo(13.4f, 5.4f)
    lineTo(12f, 4f)
    lineTo(4f, 12f)
    lineTo(12f, 20f)
    lineTo(13.4f, 18.6f)
    lineTo(7.8f, 13f)
    lineTo(20f, 13f)
    close()
}
