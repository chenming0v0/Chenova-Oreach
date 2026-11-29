// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.RouteGroup
import dev.chenova.oreach.ui.model.RouteKind
import dev.chenova.oreach.ui.model.RouteOption
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 线路选择面板：按公益 / 自建 / Tailscale / 局域网分组，显示延迟与可用性。
 */
@Composable
fun RoutePickerSheet(
    groups: List<RouteGroup>,
    selectedId: String?,
    onSelect: (RouteOption) -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(
        show = true,
        title = "选择连接线路",
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "按延迟与可用性自动排序",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            groups.forEach { group ->
                Text(
                    group.title,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
                )
                group.routes.forEach { route ->
                    RouteRow(
                        route = route,
                        selected = route.id == selectedId,
                        onClick = { onSelect(route) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteRow(route: RouteOption, selected: Boolean, onClick: () -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) primary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(enabled = route.available, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .background(primary.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconFor(route.kind),
                contentDescription = null,
                tint = if (route.available) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                route.name,
                style = MiuixTheme.textStyles.main,
                color = if (route.available) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                route.subtitle,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        LatencyBadge(route)
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier
                .size(20.dp)
                .border(
                    width = 2.dp,
                    color = if (selected) primary else MiuixTheme.colorScheme.outline,
                    shape = CircleShape,
                )
                .background(if (selected) primary else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(Modifier.size(8.dp).background(Color.White, CircleShape))
            }
        }
    }
}

@Composable
private fun LatencyBadge(route: RouteOption) {
    val (text, fg, bg) = when {
        !route.available || route.latencyMs == null ->
            Triple("超时", MiuixTheme.colorScheme.onSurfaceVariantSummary, MiuixTheme.colorScheme.surfaceVariant)
        route.latencyMs <= 20 ->
            Triple("${route.latencyMs} ms", Color(0xFF2E7D32), Color(0xFF2E7D32).copy(alpha = 0.12f))
        route.latencyMs <= 60 ->
            Triple("${route.latencyMs} ms", Color(0xFFB26A00), Color(0xFFB26A00).copy(alpha = 0.12f))
        else ->
            Triple("${route.latencyMs} ms", MiuixTheme.colorScheme.error, MiuixTheme.colorScheme.error.copy(alpha = 0.12f))
    }
    Text(
        text,
        style = MiuixTheme.textStyles.footnote2,
        color = fg,
        modifier = Modifier
            .background(bg, RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

private fun iconFor(kind: RouteKind) = when (kind) {
    RouteKind.PUBLIC, RouteKind.SELF_HOSTED -> AppIcons.Server
    RouteKind.TAILSCALE -> AppIcons.Device
    RouteKind.LAN -> AppIcons.Home
}
