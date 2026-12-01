// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 原型 js/icons.js 的 24×24 线性图标，全部用矢量路径重画。 */
private val PATHS: Map<String, String> = mapOf(
    "devices" to "M3.8 4.5h9.4a1.8 1.8 0 0 1 1.8 1.8v6.4a1.8 1.8 0 0 1-1.8 1.8H3.8A1.8 1.8 0 0 1 2 12.7V6.3a1.8 1.8 0 0 1 1.8-1.8zM5.5 18.5h6M8.5 14.5v4M17.9 8h2.7A1.4 1.4 0 0 1 22 9.4v8.2a1.4 1.4 0 0 1-1.4 1.4h-2.7a1.4 1.4 0 0 1-1.4-1.4V9.4A1.4 1.4 0 0 1 17.9 8z",
    "assist" to "M5.2 3h3.6A2.2 2.2 0 0 1 11 5.2v3.6A2.2 2.2 0 0 1 8.8 11H5.2A2.2 2.2 0 0 1 3 8.8V5.2A2.2 2.2 0 0 1 5.2 3zM15.2 13h3.6A2.2 2.2 0 0 1 21 15.2v3.6A2.2 2.2 0 0 1 18.8 21h-3.6A2.2 2.2 0 0 1 13 18.8v-3.6A2.2 2.2 0 0 1 15.2 13zM14 7h4.5A1.5 1.5 0 0 1 20 8.5V11M10 17H5.5A1.5 1.5 0 0 1 4 15.5V13",
    "server" to "M5.5 4h13A2 2 0 0 1 20.5 6v3a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM5.5 13h13a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z",
    "server2" to "M7 7.5h.01M7 16.5h.01M11 7.5h6M11 16.5h6",
    "me" to "M12 4a4 4 0 1 0 0 8a4 4 0 1 0 0-8zM4.5 20.5c1.2-3.6 4.2-5.5 7.5-5.5s6.3 1.9 7.5 5.5",
    "chev-r" to "M9.5 6l6 6-6 6",
    "chev-d" to "M6 9.5l6 6 6-6",
    "chev-u" to "M6 14.5l6-6 6 6",
    "chev-l" to "M14.5 6l-6 6 6 6",
    "scan" to "M4 8.5V6a2 2 0 0 1 2-2h2.5M15.5 4H18a2 2 0 0 1 2 2v2.5M20 15.5V18a2 2 0 0 1-2 2h-2.5M8.5 20H6a2 2 0 0 1-2-2v-2.5M4 12h16",
    "plus" to "M12 5v14M5 12h14",
    "check" to "M5 12.5l4.5 4.5L19 7.5",
    "refresh" to "M20 11a8 8 0 1 0-2.3 5.7M20 5v6h-6",
    "eye" to "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12zM12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z",
    "eye-off" to "M3 3l18 18M10.6 5.6c.5-.1.9-.1 1.4-.1 6 0 9.5 6.5 9.5 6.5a17 17 0 0 1-3.2 4M6.4 6.5C3.9 8.2 2.5 12 2.5 12S6 18.5 12 18.5c1.6 0 3.1-.4 4.4-1.1M9.9 9.9a3 3 0 0 0 4.2 4.2",
    "close" to "M6 6l12 12M18 6L6 18",
    "min" to "M6 12h12",
    "max" to "M6 6h12v12H6z",
    "win" to "M3 5.6l7.5-1.1v7H3zM11.5 4.4L21 3v8.5h-9.5zM3 12.5h7.5v7L3 18.4zM11.5 12.5H21V21l-9.5-1.4z",
    "file" to "M12 3.5v11M7.5 10l4.5 4.5 4.5-4.5M4.5 15.5v3a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-3",
    "mail" to "M3 5h18v14H3zM3.5 7l8.5 6 8.5-6",
    "help" to "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18zM9.6 9.5a2.5 2.5 0 1 1 3.4 2.3c-.6.3-1 .8-1 1.5v.4M12 17h.01",
    "code" to "M8.5 7L3.5 12l5 5M15.5 7l5 5-5 5M13.5 4.5l-3 15",
    "gear" to "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6zM19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z",
    "shield" to "M12 3l7.5 3v5.5c0 4.6-3.2 8.3-7.5 9.5-4.3-1.2-7.5-4.9-7.5-9.5V6zM9 12l2 2 4-4",
    "swap" to "M7 4.5L3.5 8 7 11.5M3.5 8H16M17 12.5l3.5 3.5-3.5 3.5M20.5 16H8",
    "copy" to "M8.5 8.5h12v12h-12zM15.5 8.5V6A2.5 2.5 0 0 0 13 3.5H6A2.5 2.5 0 0 0 3.5 6v7A2.5 2.5 0 0 0 6 15.5h2.5",
    "logout" to "M14 4.5h3.5a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H14M10 16.5L5.5 12 10 7.5M5.5 12H15",
    "trash" to "M4.5 7h15M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13",
    "globe" to "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18zM3 12h18M12 3c2.5 2.6 3.7 5.6 3.7 9s-1.2 6.4-3.7 9c-2.5-2.6-3.7-5.6-3.7-9S9.5 5.6 12 3z",
    "key" to "M8 11a4 4 0 1 0 0 8a4 4 0 1 0 0-8zM11 12l8.5-8.5M16.5 6.5L19 9M14 9l2 2",
    "paste" to "M5 4.5h14v16H5zM9 4.5V3.8c0-.7.6-1.3 1.3-1.3h3.4c.7 0 1.3.6 1.3 1.3v.7M9 11h6M9 15h4",
    "bolt" to "M13 2.5L5 13.5h6l-1 8 8-11h-6z",
    "more" to "",
    "power" to "M12 3.5v8M7.2 6.6a7.5 7.5 0 1 0 9.6 0",
    "folder" to "M3.5 7.5a2 2 0 0 1 2-2h4l2 2h7a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2zM8.5 13.5h7M13 11l2.5 2.5L13 16",
    "play" to "M3 5h18v14H3zM10 9.5v5l4.5-2.5z",
    "terminal" to "M3 4.5h18v15H3zM7 9.5l3 2.5-3 2.5M12.5 15H17",
    "grid" to "M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z",
    "info" to "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18zM12 11v5.5M12 7.8h.01",
    "star" to "M12 3.8l2.5 5.1 5.6.8-4 3.9.9 5.6-5-2.6-5 2.6.9-5.6-4-3.9 5.6-.8z",
    "hand" to "M9 11V5.5a1.5 1.5 0 0 1 3 0V11M12 10V4a1.5 1.5 0 0 1 3 0v6M15 10.5V6a1.5 1.5 0 0 1 3 0v7.5a7 7 0 0 1-7 7h-.6a6 6 0 0 1-4.5-2.1L3.5 15a1.6 1.6 0 0 1 2.3-2.2L9 15v-4",
    "bell" to "M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 2h-15zM10 20.5h4",
    "menu" to "M4.5 7h15M4.5 12h15M4.5 17h15",
    "screens" to "M2.5 5h13v10h-13zM16.5 9h5v10h-5zM6 18.5h6",
    "mic" to "M9 3.5h6v11H9zM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v2.5",
    "sliders" to "M3.5 4.5h17v6h-17zM3.5 13.5h17v6h-17z",
    "restart" to "M4.5 12a7.5 7.5 0 1 0 2.4-5.5M4.5 4v4.5H9",
    "port" to "M3.5 6h7v12h-7zM13.5 6h7v12h-7zM7 10v4M17 10v4",
    "image" to "M3.5 4.5h17v15h-17zM9 8a1.6 1.6 0 1 0 0 3.2a1.6 1.6 0 1 0 0-3.2zM20.5 15.5l-5-5-9 9",
    "window" to "M3.5 4.5h17v15h-17zM3.5 9h17",
    "volume" to "M4.5 9.5h3l4.5-4v13l-4.5-4h-3zM15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11",
    "cube" to "M12 3l8 4.5v9L12 21l-8-4.5v-9zM4 7.5l8 4.5 8-4.5M12 12v9",
    "expand" to "M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5",
    "exit" to "M10 4.5H6.5a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2H10M14 16.5l4.5-4.5L14 7.5M18.5 12H9",
    "route" to "M6 15.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5zM18 3.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5zM8.5 18H15a3 3 0 0 0 0-6H9a3 3 0 0 1 0-6h6.5",
    "share" to "M17.5 3a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5zM6.5 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5zM17.5 16a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5zM8.7 10.8l6.6-4M8.7 13.2l6.6 4",
    "keyboard" to "M2.5 6h19v12h-19zM6 9.5h.01M9.3 9.5h.01M12.6 9.5h.01M15.9 9.5h.01M18 9.5h.01M6 12.3h.01M9.3 12.3h.01M12.6 12.3h.01M15.9 12.3h.01M18 12.3h.01M8 15.2h8",
    "monitor" to "M3 4.5h18v12.5H3zM8.5 20h7",
    "pencil" to "M4 20l1-4.5L15.5 5a2.1 2.1 0 0 1 3 3L8 18.5zM13.5 7l3 3",
    "lock" to "M5 10.5h14v10H5zM8 10.5V8a4 4 0 0 1 8 0v2.5",
    "chart" to "M3.5 4.5h17v15h-17zM7 15l3-4 3 2.5 4-5.5",
    "hide" to "M4 8V5.5A1.5 1.5 0 0 1 5.5 4H8M16 4h2.5A1.5 1.5 0 0 1 20 5.5V8M20 16v2.5a1.5 1.5 0 0 1-1.5 1.5H16M8 20H5.5A1.5 1.5 0 0 1 4 18.5V16M9 12h6",
    "cast" to "M3 9.5h18v11H3zM8.6 6.6a4.9 4.9 0 0 1 6.8 0M6 4a8.6 8.6 0 0 1 12 0",
    "android" to "M7 9h10v8H7zM8 9a4 4 0 0 1 8 0M9 5.5L8 4M15 5.5L16 4M10 7h.01M14 7h.01M9 17v3M15 17v3M7 11H5M17 11h2",
)

private val FILLED = setOf("win", "android")

/** 双层服务器图标：沿用原型 fwq.svg 的坐标与镂空结构。 */
private fun serverPath(): String {
    fun panel(y: Float, h: Float): String {
        val r = 4.3f
        return "M83.3 ${y}h46.9a$r $r 0 0 1 $r $r v${h - 8.6f}a$r $r 0 0 1 -$r $r H83.3a$r $r 0 0 1 -$r -$r V${y + 4.3f}a$r $r 0 0 1 $r -$r z"
    }
    fun slots(y: Float): String = listOf(87.9f, 95.1f, 102.3f).joinToString("") { x ->
        "M$x ${y}a2.8 2.8 0 0 1 2.8 2.8v9.2a2.8 2.8 0 0 1-5.6 0v-9.2a2.8 2.8 0 0 1 2.8-2.8z"
    }
    fun led(cy: Float): String = "M115.5 ${cy}a4.8 4.8 0 1 0 9.6 0a4.8 4.8 0 1 0-9.6 0z"
    return panel(52.5f, 25.5f) + slots(57.7f) + led(65.3f) + panel(83.5f, 25.2f) + slots(88.5f) + led(95.9f)
}

@Composable
fun DIcon(name: String, size: Dp, tint: Color, stroke: Float = 1.8f) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        if (name == "more") {
            listOf(5.5f, 12f, 18.5f).forEach { y ->
                drawCircle(tint, radius = 1.4f * s, center = Offset(12f * s, y * s))
            }
            return@Canvas
        }
        if (name == "srv") {
            val path = PathParser().parsePathString(serverPath()).toPath().apply { fillType = PathFillType.EvenOdd }
            scale(scale = s, pivot = Offset.Zero) {
                translate(left = 3.11f, top = 3f) {
                    scale(scale = 0.3203f, pivot = Offset.Zero) {
                        translate(left = -79f, top = -52.5f) {
                            drawPath(path, tint)
                        }
                    }
                }
            }
            return@Canvas
        }
        val raw = PATHS[name] ?: return@Canvas
        if (raw.isBlank()) return@Canvas
        val cleaned = raw.replace(Regex("<[^>]+>"), "")
        val path = PathParser().parsePathString(cleaned).toPath()
        scale(scale = s, pivot = Offset.Zero) {
            if (name in FILLED) {
                drawPath(path, tint, style = Fill)
            } else {
                drawPath(path, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
