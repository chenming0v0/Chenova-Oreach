// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import io.github.chenming0v0.oreach.ui.theme.PrototypeGlyph

/** 桌面与手机、远控共享图标，保持原型多形状的填充与描边。 */
@Composable
fun DIcon(name: String, size: Dp, tint: Color, stroke: Float = 1.8f) {
    PrototypeGlyph(name, size, tint, stroke)
}
