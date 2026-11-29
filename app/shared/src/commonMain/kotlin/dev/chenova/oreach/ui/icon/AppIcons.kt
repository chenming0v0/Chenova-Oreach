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
    val Person: ImageVector by lazy { build("Person") { personPath() } }
    val Assist: ImageVector by lazy { build("Assist") { assistPath() } }
    val Chevron: ImageVector by lazy { build("Chevron") { chevronPath() } }
    val Key: ImageVector by lazy { build("Key") { keyPath() } }
    val Info: ImageVector by lazy { build("Info") { infoPath() } }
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

private fun PathBuilder.personPath() {
    moveTo(12f, 4f)
    curveTo(15.3f, 4f, 18f, 6.7f, 18f, 10f)
    curveTo(18f, 13.3f, 15.3f, 16f, 12f, 16f)
    curveTo(8.7f, 16f, 6f, 13.3f, 6f, 10f)
    curveTo(6f, 6.7f, 8.7f, 4f, 12f, 4f)
    close()
    moveTo(4f, 21f)
    curveTo(4f, 16.7f, 7.6f, 14f, 12f, 14f)
    curveTo(16.4f, 14f, 20f, 16.7f, 20f, 21f)
    close()
}

private fun PathBuilder.assistPath() {
    moveTo(3f, 4f)
    lineTo(21f, 4f)
    lineTo(21f, 15f)
    lineTo(3f, 15f)
    close()
    moveTo(9f, 18f)
    lineTo(15f, 18f)
    lineTo(15f, 21f)
    lineTo(9f, 21f)
    close()
    moveTo(16.5f, 8f)
    lineTo(20.5f, 12f)
    lineTo(18f, 12.5f)
    lineTo(19f, 16f)
    lineTo(17f, 16.5f)
    lineTo(16f, 13f)
    lineTo(14f, 14.5f)
    close()
}

private fun PathBuilder.chevronPath() {
    moveTo(9f, 6f)
    lineTo(15f, 12f)
    lineTo(9f, 18f)
    lineTo(7.6f, 16.6f)
    lineTo(12.2f, 12f)
    lineTo(7.6f, 7.4f)
    close()
}

private fun PathBuilder.keyPath() {
    moveTo(8f, 4f)
    curveTo(11.3f, 4f, 14f, 6.7f, 14f, 10f)
    curveTo(14f, 10.7f, 13.9f, 11.3f, 13.7f, 11.9f)
    lineTo(21f, 19.2f)
    lineTo(21f, 21f)
    lineTo(19f, 21f)
    lineTo(18f, 20f)
    lineTo(16f, 20f)
    lineTo(16f, 18f)
    lineTo(14f, 18f)
    lineTo(12.6f, 16.6f)
    curveTo(11.2f, 17.5f, 9.7f, 18f, 8f, 18f)
    curveTo(4.7f, 18f, 2f, 15.3f, 2f, 12f)
    curveTo(2f, 8.7f, 4.7f, 4f, 8f, 4f)
    close()
}

private fun PathBuilder.infoPath() {
    moveTo(12f, 2f)
    curveTo(17.5f, 2f, 22f, 6.5f, 22f, 12f)
    curveTo(22f, 17.5f, 17.5f, 22f, 12f, 22f)
    curveTo(6.5f, 22f, 2f, 17.5f, 2f, 12f)
    curveTo(2f, 6.5f, 6.5f, 2f, 12f, 2f)
    close()
    moveTo(11f, 10f)
    lineTo(13f, 10f)
    lineTo(13f, 17f)
    lineTo(11f, 17f)
    close()
    moveTo(11f, 6f)
    lineTo(13f, 6f)
    lineTo(13f, 8f)
    lineTo(11f, 8f)
    close()
}
