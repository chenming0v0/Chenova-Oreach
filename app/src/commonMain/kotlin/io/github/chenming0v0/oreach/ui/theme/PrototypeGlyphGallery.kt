// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.desktop.DIcon
import io.github.chenming0v0.oreach.ui.phone.PhoneIcon
import io.github.chenming0v0.oreach.ui.session.Glyph

/** 云端图集入口：三列使用三个既有 API，列内分别显示 14/24/40dp。 */
@Composable
fun PrototypeGlyphGallery(modifier: Modifier = Modifier, names: List<String> = prototypeGlyphNames + "android") {
    val c = OreachTheme.colors
    Column(modifier.background(c.bg).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (name in names) {
            Column(Modifier.fillMaxWidth().testTag("prototype-glyph-$name")) {
                BasicText(name, style = OreachTheme.type.caption.copy(color = c.onSurface))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(3) { api ->
                        Row(Modifier.width(90.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            for (size in listOf(14.dp, 24.dp, 40.dp)) {
                                when (api) {
                                    0 -> Glyph(name, size, c.onSurface)
                                    1 -> PhoneIcon(name, size, c.onSurface)
                                    else -> DIcon(name, size, c.onSurface)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
