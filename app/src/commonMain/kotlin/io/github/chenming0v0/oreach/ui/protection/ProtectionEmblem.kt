// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.protection

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.oreachBrandLogoPainter

@Composable
internal fun ProtectionEmblem() {
    val primary = OreachTheme.colors.primary
    Box(Modifier.size(144.dp).semantics { contentDescription = "辰夕易达白色保护盾牌" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val s = size.minDimension
            drawCircle(Brush.radialGradient(listOf(primary.copy(alpha = .20f), Color.Transparent)), radius = s / 2)
            val shield = Path().apply {
                moveTo(s * .5f, s * .08f)
                cubicTo(s * .39f, s * .17f, s * .25f, s * .19f, s * .19f, s * .19f)
                lineTo(s * .19f, s * .48f)
                cubicTo(s * .19f, s * .69f, s * .33f, s * .83f, s * .5f, s * .91f)
                cubicTo(s * .67f, s * .83f, s * .81f, s * .69f, s * .81f, s * .48f)
                lineTo(s * .81f, s * .19f)
                cubicTo(s * .75f, s * .19f, s * .61f, s * .17f, s * .5f, s * .08f)
                close()
            }
            drawPath(shield, Color.White)
            scale(.84f, .84f, Offset(s / 2, s / 2)) {
                drawPath(shield, primary.copy(alpha = .14f), style = Stroke(width = 2.dp.toPx()))
            }
        }
        Image(oreachBrandLogoPainter(), contentDescription = null, modifier = Modifier.offset(y = (-3).dp).size(46.dp))
    }
}
