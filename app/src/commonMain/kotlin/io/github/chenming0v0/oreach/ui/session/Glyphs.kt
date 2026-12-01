// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 原型 js/icons.js 的线性图标，按 24×24 画布手绘。
 * 颜色统一由 tint 决定，避免每个图标单独存一份着色矢量。
 */
private object GlyphPaths {
    val paths: Map<String, String> = mapOf(
        "devices" to "<rect x=\"2\" y=\"4.5\" width=\"13\" height=\"10\" rx=\"1.8\"/><path d=\"M5.5 18.5h6M8.5 14.5v4\"/><rect x=\"16.5\" y=\"8\" width=\"5.5\" height=\"11\" rx=\"1.4\"/>",
        "assist" to "<rect x=\"3\" y=\"3\" width=\"8\" height=\"8\" rx=\"2.2\"/><rect x=\"13\" y=\"13\" width=\"8\" height=\"8\" rx=\"2.2\"/><path d=\"M14 7h4.5A1.5 1.5 0 0 1 20 8.5V11M10 17H5.5A1.5 1.5 0 0 1 4 15.5V13\"/>",
        "server" to "<rect x=\"3.5\" y=\"4\" width=\"17\" height=\"7\" rx=\"2\"/><rect x=\"3.5\" y=\"13\" width=\"17\" height=\"7\" rx=\"2\"/><path d=\"M7 7.5h.01M7 16.5h.01M11 7.5h6M11 16.5h6\"/>",
        "srv" to "<rect x=\"3.5\" y=\"4\" width=\"17\" height=\"7\" rx=\"2\"/><rect x=\"3.5\" y=\"13\" width=\"17\" height=\"7\" rx=\"2\"/><path d=\"M7 7.5h.01M7 16.5h.01M11 7.5h6M11 16.5h6\"/>",
        "me" to "<circle cx=\"12\" cy=\"8\" r=\"4\"/><path d=\"M4.5 20.5c1.2-3.6 4.2-5.5 7.5-5.5s6.3 1.9 7.5 5.5\"/>",
        "chev-r" to "<path d=\"M9.5 6l6 6-6 6\"/>",
        "chev-d" to "<path d=\"M6 9.5l6 6 6-6\"/>",
        "chev-u" to "<path d=\"M6 14.5l6-6 6 6\"/>",
        "chev-l" to "<path d=\"M14.5 6l-6 6 6 6\"/>",
        "scan" to "<path d=\"M4 8.5V6a2 2 0 0 1 2-2h2.5M15.5 4H18a2 2 0 0 1 2 2v2.5M20 15.5V18a2 2 0 0 1-2 2h-2.5M8.5 20H6a2 2 0 0 1-2-2v-2.5M4 12h16\"/>",
        "plus" to "<path d=\"M12 5v14M5 12h14\"/>",
        "check" to "<path d=\"M5 12.5l4.5 4.5L19 7.5\"/>",
        "refresh" to "<path d=\"M20 11a8 8 0 1 0-2.3 5.7M20 5v6h-6\"/>",
        "eye" to "<path d=\"M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/>",
        "eye-off" to "<path d=\"M3 3l18 18M10.6 5.6c.5-.1.9-.1 1.4-.1 6 0 9.5 6.5 9.5 6.5a17 17 0 0 1-3.2 4M6.4 6.5C3.9 8.2 2.5 12 2.5 12S6 18.5 12 18.5c1.6 0 3.1-.4 4.4-1.1M9.9 9.9a3 3 0 0 0 4.2 4.2\"/>",
        "close" to "<path d=\"M6 6l12 12M18 6L6 18\"/>",
        "min" to "<path d=\"M6 12h12\"/>",
        "max" to "<rect x=\"6\" y=\"6\" width=\"12\" height=\"12\" rx=\"1.5\"/>",
        "win" to "<path d=\"M3 5.6l7.5-1.1v7H3zM11.5 4.4L21 3v8.5h-9.5zM3 12.5h7.5v7L3 18.4zM11.5 12.5H21V21l-9.5-1.4z\"/>",
        "file" to "<path d=\"M12 3.5v11M7.5 10l4.5 4.5 4.5-4.5M4.5 15.5v3a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-3\"/>",
        "mail" to "<rect x=\"3\" y=\"5\" width=\"18\" height=\"14\" rx=\"2.5\"/><path d=\"M3.5 7l8.5 6 8.5-6\"/>",
        "help" to "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M9.6 9.5a2.5 2.5 0 1 1 3.4 2.3c-.6.3-1 .8-1 1.5v.4M12 17h.01\"/>",
        "code" to "<path d=\"M8.5 7L3.5 12l5 5M15.5 7l5 5-5 5M13.5 4.5l-3 15\"/>",
        "gear" to "<circle cx=\"12\" cy=\"12\" r=\"3\"/><path d=\"M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z\"/>",
        "shield" to "<path d=\"M12 3l7.5 3v5.5c0 4.6-3.2 8.3-7.5 9.5-4.3-1.2-7.5-4.9-7.5-9.5V6z\"/><path d=\"M9 12l2 2 4-4\"/>",
        "swap" to "<path d=\"M7 4.5L3.5 8 7 11.5M3.5 8H16M17 12.5l3.5 3.5-3.5 3.5M20.5 16H8\"/>",
        "copy" to "<rect x=\"8.5\" y=\"8.5\" width=\"12\" height=\"12\" rx=\"2.5\"/><path d=\"M15.5 8.5V6A2.5 2.5 0 0 0 13 3.5H6A2.5 2.5 0 0 0 3.5 6v7A2.5 2.5 0 0 0 6 15.5h2.5\"/>",
        "logout" to "<path d=\"M14 4.5h3.5a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H14M10 16.5L5.5 12 10 7.5M5.5 12H15\"/>",
        "trash" to "<path d=\"M4.5 7h15M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13\"/>",
        "globe" to "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M3 12h18M12 3c2.5 2.6 3.7 5.6 3.7 9s-1.2 6.4-3.7 9c-2.5-2.6-3.7-5.6-3.7-9S9.5 5.6 12 3z\"/>",
        "key" to "<circle cx=\"8\" cy=\"15\" r=\"4\"/><path d=\"M11 12l8.5-8.5M16.5 6.5L19 9M14 9l2 2\"/>",
        "paste" to "<rect x=\"5\" y=\"4.5\" width=\"14\" height=\"16\" rx=\"2.5\"/><path d=\"M9 4.5V3.8c0-.7.6-1.3 1.3-1.3h3.4c.7 0 1.3.6 1.3 1.3v.7M9 11h6M9 15h4\"/>",
        "bolt" to "<path d=\"M13 2.5L5 13.5h6l-1 8 8-11h-6z\"/>",
        "more" to "<circle cx=\"12\" cy=\"5.5\" r=\"1.4\"/><circle cx=\"12\" cy=\"12\" r=\"1.4\"/><circle cx=\"12\" cy=\"18.5\" r=\"1.4\"/>",
        "power" to "<path d=\"M12 3.5v8\"/><path d=\"M7.2 6.6a7.5 7.5 0 1 0 9.6 0\"/>",
        "folder" to "<path d=\"M3.5 7.5a2 2 0 0 1 2-2h4l2 2h7a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z\"/><path d=\"M8.5 13.5h7M13 11l2.5 2.5L13 16\"/>",
        "play" to "<rect x=\"3\" y=\"5\" width=\"18\" height=\"14\" rx=\"3\"/><path d=\"M10 9.5v5l4.5-2.5z\"/>",
        "terminal" to "<rect x=\"3\" y=\"4.5\" width=\"18\" height=\"15\" rx=\"2.5\"/><path d=\"M7 9.5l3 2.5-3 2.5M12.5 15H17\"/>",
        "grid" to "<rect x=\"4\" y=\"4\" width=\"7\" height=\"7\" rx=\"2\"/><rect x=\"13\" y=\"4\" width=\"7\" height=\"7\" rx=\"2\"/><rect x=\"4\" y=\"13\" width=\"7\" height=\"7\" rx=\"2\"/><rect x=\"13\" y=\"13\" width=\"7\" height=\"7\" rx=\"2\"/>",
        "info" to "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 11v5.5M12 7.8h.01\"/>",
        "star" to "<path d=\"M12 3.8l2.5 5.1 5.6.8-4 3.9.9 5.6-5-2.6-5 2.6.9-5.6-4-3.9 5.6-.8z\"/>",
        "bell" to "<path d=\"M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 2h-15zM10 20.5h4\"/>",
        "menu" to "<path d=\"M4.5 7h15M4.5 12h15M4.5 17h15\"/>",
        "screens" to "<rect x=\"2.5\" y=\"5\" width=\"13\" height=\"10\" rx=\"1.8\"/><rect x=\"16.5\" y=\"9\" width=\"5\" height=\"10\" rx=\"1.4\"/><path d=\"M6 18.5h6\"/>",
        "mic" to "<rect x=\"9\" y=\"3.5\" width=\"6\" height=\"11\" rx=\"3\"/><path d=\"M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v2.5\"/>",
        "sliders" to "<rect x=\"3.5\" y=\"4.5\" width=\"17\" height=\"6\" rx=\"3\"/><rect x=\"3.5\" y=\"13.5\" width=\"17\" height=\"6\" rx=\"3\"/><circle cx=\"8\" cy=\"7.5\" r=\"1.4\"/><circle cx=\"16\" cy=\"16.5\" r=\"1.4\"/>",
        "restart" to "<path d=\"M4.5 12a7.5 7.5 0 1 0 2.4-5.5M4.5 4v4.5H9\"/>",
        "port" to "<rect x=\"3.5\" y=\"6\" width=\"7\" height=\"12\" rx=\"2\"/><rect x=\"13.5\" y=\"6\" width=\"7\" height=\"12\" rx=\"2\"/><path d=\"M7 10v4M17 10v4\"/>",
        "image" to "<rect x=\"3.5\" y=\"4.5\" width=\"17\" height=\"15\" rx=\"2.5\"/><circle cx=\"9\" cy=\"9.5\" r=\"1.6\"/><path d=\"M20.5 15.5l-5-5-9 9\"/>",
        "window" to "<rect x=\"3.5\" y=\"4.5\" width=\"17\" height=\"15\" rx=\"2.5\"/><path d=\"M3.5 9h17\"/>",
        "volume" to "<path d=\"M4.5 9.5h3l4.5-4v13l-4.5-4h-3z\"/><path d=\"M15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11\"/>",
        "cube" to "<path d=\"M12 3l8 4.5v9L12 21l-8-4.5v-9z\"/><path d=\"M4 7.5l8 4.5 8-4.5M12 12v9\"/>",
        "expand" to "<path d=\"M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5\"/>",
        "exit" to "<path d=\"M10 4.5H6.5a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2H10M14 16.5l4.5-4.5L14 7.5M18.5 12H9\"/>",
        "route" to "<circle cx=\"6\" cy=\"18\" r=\"2.5\"/><circle cx=\"18\" cy=\"6\" r=\"2.5\"/><path d=\"M8.5 18H15a3 3 0 0 0 0-6H9a3 3 0 0 1 0-6h6.5\"/>",
        "share" to "<circle cx=\"17.5\" cy=\"5.5\" r=\"2.5\"/><circle cx=\"6.5\" cy=\"12\" r=\"2.5\"/><circle cx=\"17.5\" cy=\"18.5\" r=\"2.5\"/><path d=\"M8.7 10.8l6.6-4M8.7 13.2l6.6 4\"/>",
        "keyboard" to "<rect x=\"2.5\" y=\"6\" width=\"19\" height=\"12\" rx=\"2.5\"/><path d=\"M6 9.5h.01M9.3 9.5h.01M12.6 9.5h.01M15.9 9.5h.01M18 9.5h.01M6 12.3h.01M9.3 12.3h.01M12.6 12.3h.01M15.9 12.3h.01M18 12.3h.01M8 15.2h8\"/>",
        "desk" to "<rect x=\"3\" y=\"4\" width=\"18\" height=\"13\" rx=\"2.2\"/><path d=\"M9 20.5h6M12 17v3.5\"/><rect x=\"6\" y=\"7\" width=\"3\" height=\"2.6\" rx=\".8\"/><rect x=\"6\" y=\"11.2\" width=\"3\" height=\"2.6\" rx=\".8\"/>",
        "monitor" to "<rect x=\"3\" y=\"4.5\" width=\"18\" height=\"12.5\" rx=\"2.2\"/><path d=\"M8.5 20h7\"/>",
        "rotate" to "<path d=\"M4.5 12a7.5 7.5 0 0 1 12.8-5.3L19.5 9M19.5 4.5V9H15\"/><path d=\"M19.5 12a7.5 7.5 0 0 1-12.8 5.3L4.5 15M4.5 19.5V15H9\"/>",
        "pip" to "<rect x=\"3\" y=\"5\" width=\"18\" height=\"14\" rx=\"2.5\"/><rect x=\"12\" y=\"11.5\" width=\"6\" height=\"4.5\" rx=\"1\"/>",
        "mouse" to "<rect x=\"6.5\" y=\"3\" width=\"11\" height=\"18\" rx=\"5.5\"/><path d=\"M12 3v6.5M6.5 9.5h11\"/>",
        "lock" to "<rect x=\"5\" y=\"10.5\" width=\"14\" height=\"10\" rx=\"2.5\"/><path d=\"M8 10.5V8a4 4 0 0 1 8 0v2.5\"/>",
        "gamepad" to "<path d=\"M7.5 8h9a4.5 4.5 0 0 1 4.4 5.4l-.7 3.3a2.6 2.6 0 0 1-4.6 1L14 16h-4l-1.6 1.7a2.6 2.6 0 0 1-4.6-1l-.7-3.3A4.5 4.5 0 0 1 7.5 8z\"/><path d=\"M8 11v3M6.5 12.5h3M15.5 12h.01M17.5 13.5h.01\"/>",
        "plug" to "<path d=\"M9 3.5v4M15 3.5v4M7 7.5h10v3a5 5 0 0 1-10 0zM12 15.5v5\"/>",
        "apps" to "<circle cx=\"7.5\" cy=\"7.5\" r=\"3\"/><circle cx=\"16.5\" cy=\"7.5\" r=\"3\"/><circle cx=\"7.5\" cy=\"16.5\" r=\"3\"/><circle cx=\"16.5\" cy=\"16.5\" r=\"3\"/>",
        "hand" to "<path d=\"M9 11V5.5a1.5 1.5 0 0 1 3 0V11M12 10V4a1.5 1.5 0 0 1 3 0v6M15 10.5V6a1.5 1.5 0 0 1 3 0v7.5a7 7 0 0 1-7 7h-.6a6 6 0 0 1-4.5-2.1L3.5 15a1.6 1.6 0 0 1 2.3-2.2L9 15v-4\"/>",
        "keymap" to "<rect x=\"3.5\" y=\"3.5\" width=\"17\" height=\"17\" rx=\"3\"/><path d=\"M8.5 16.5l3.5-9 3.5 9M9.7 13.5h4.6\"/>",
        "cast" to "<rect x=\"3\" y=\"9.5\" width=\"18\" height=\"11\" rx=\"2.5\"/><path d=\"M8.6 6.6a4.9 4.9 0 0 1 6.8 0M6 4a8.6 8.6 0 0 1 12 0\"/>",
        "pencil" to "<path d=\"M4 20l1-4.5L15.5 5a2.1 2.1 0 0 1 3 3L8 18.5zM13.5 7l3 3\"/>",
        "backspace" to "<path d=\"M9 5.5h10.5A1.5 1.5 0 0 1 21 7v10a1.5 1.5 0 0 1-1.5 1.5H9L3 12z\"/><path d=\"M12 9.5l5 5M17 9.5l-5 5\"/>",
        "chart" to "<rect x=\"3.5\" y=\"4.5\" width=\"17\" height=\"15\" rx=\"2.5\"/><path d=\"M7 15l3-4 3 2.5 4-5.5\"/>",
        "hide" to "<path d=\"M4 8V5.5A1.5 1.5 0 0 1 5.5 4H8M16 4h2.5A1.5 1.5 0 0 1 20 5.5V8M20 16v2.5a1.5 1.5 0 0 1-1.5 1.5H16M8 20H5.5A1.5 1.5 0 0 1 4 18.5V16M9 12h6\"/>",
    )

    val filled: Set<String> = setOf("win", "more", "play")
}

private val glyphCache = mutableMapOf<String, ImageVector>()

private fun glyphVector(name: String, strokeWidth: Float): ImageVector {
    val key = "$name@$strokeWidth"
    glyphCache[key]?.let { return it }
    val data = GlyphPaths.paths[name].orEmpty()
    val filled = name in GlyphPaths.filled
    val builder = ImageVector.Builder(
        name = "oreach-$name",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    builder.addPath(
        pathData = PathParser().parsePathString(data).toNodes(),
        pathFillType = PathFillType.EvenOdd,
        fill = if (filled) SolidColor(Color.Black) else null,
        stroke = if (filled) null else SolidColor(Color.Black),
        strokeLineWidth = if (filled) 0f else strokeWidth,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    )
    return builder.build().also { glyphCache[key] = it }
}

@Composable
fun Glyph(
    name: String,
    size: Dp,
    tint: Color = Color.White,
    strokeWidth: Float = 1.8f,
    modifier: Modifier = Modifier,
) {
    val vector = remember(name, strokeWidth) { glyphVector(name, strokeWidth) }
    Image(
        imageVector = vector,
        contentDescription = null,
        modifier = modifier.size(size),
        colorFilter = ColorFilter.tint(tint),
        contentScale = ContentScale.Fit,
    )
}
