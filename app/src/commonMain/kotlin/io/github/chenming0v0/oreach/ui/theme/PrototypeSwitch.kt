// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
fun PrototypeSwitch(on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = OreachTheme.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduced = LocalPrototypeMotion.current.reduced
    val down = pressed && enabled
    val color by animateColorAsState(if (on) c.primary else c.surface3, tween(if (reduced) 1 else 350, easing = OreachMotion.out), label = "switch-background")
    val width by animateFloatAsState(if (down) 28f else 22f, tween(if (reduced) 1 else 300, easing = OreachMotion.spring), label = "switch-width")
    val left by animateFloatAsState(if (on) (if (down) 18f else 24f) else 4f, tween(if (reduced) 1 else 550, easing = OreachMotion.spring), label = "switch-left")
    Box(modifier.size(50.dp, 30.dp).clip(CircleShape).background(color)
        .toggleable(value = on, interactionSource = source, indication = null, enabled = enabled, role = Role.Switch, onValueChange = onChange)) {
        Box(Modifier.offset(left.dp, 4.dp).size(width.dp, 22.dp).shadow(1.dp, CircleShape).clip(CircleShape).background(Color.White))
    }
}
