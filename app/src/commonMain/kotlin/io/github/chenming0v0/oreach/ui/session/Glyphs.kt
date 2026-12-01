// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import io.github.chenming0v0.oreach.ui.theme.PrototypeGlyph

/** 保留远控、键位和扫码的既有调用接口，共用原型精确几何。 */
@Composable
fun Glyph(
    name: String,
    size: Dp,
    tint: Color = Color.White,
    strokeWidth: Float = 1.8f,
    modifier: Modifier = Modifier,
) {
    PrototypeGlyph(name, size, tint, strokeWidth, modifier)
}
