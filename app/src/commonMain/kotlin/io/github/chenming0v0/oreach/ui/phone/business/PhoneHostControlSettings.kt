// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.LocalUiHostControl
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun HostControlSettings(state: PhoneUiState) {
    val controls = LocalUiHostControl.current ?: return
    val status by controls.state.collectAsState()
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { state.push(PhoneModal.Privileges()) }
        .padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            PText("特权管理", PhoneType.body)
            PText(status.items.firstOrNull { it.id == status.selected }?.title ?: "普通无障碍", PhoneType.small, OreachTheme.colors.onSurface2)
        }
        ChevronRight()
    }
}
