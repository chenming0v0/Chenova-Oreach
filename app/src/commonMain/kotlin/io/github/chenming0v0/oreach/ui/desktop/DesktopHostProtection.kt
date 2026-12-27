// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.UiAction
import io.github.chenming0v0.oreach.ui.integration.UiWindowAction
import io.github.chenming0v0.oreach.ui.integration.UiSnapshot
import io.github.chenming0v0.oreach.ui.protection.HostProtectionScreen
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.oreachBrandLogoPainter

@Composable
internal fun DesktopHostProtection(model: DesktopModel, dragArea: @Composable (@Composable () -> Unit) -> Unit,
    snapshot: UiSnapshot) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(48.dp).background(desktopPalette().sideBg).padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                dragArea {
                    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(oreachBrandLogoPainter(), null, Modifier.size(18.dp))
                        DTxt("辰夕易达", color = OreachTheme.colors.onSurface)
                    }
                }
            }
            DIconButton("min", label = "最小化", onClick = { model.perform(UiAction.Window(UiWindowAction.Minimize), announce = false) })
            DIconButton("max", label = "最大化或还原", onClick = { model.perform(UiAction.Window(UiWindowAction.ToggleMaximize), announce = false) })
            DIconButton("close", label = "收进托盘", onClick = { model.perform(UiAction.Window(UiWindowAction.Close), announce = false) })
        }
        HostProtectionScreen(snapshot, Modifier.weight(1f)) { model.perform(UiAction.Stop, announce = false) }
    }
}
