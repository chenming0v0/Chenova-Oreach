// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.SinkBox
import io.github.chenming0v0.oreach.ui.session.SourceSquare
import io.github.chenming0v0.oreach.ui.session.rememberLoopFraction
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics

@Composable
internal fun ScanSheet(
    result: ScanResult,
    loggedInName: String?,
    modifier: Modifier = Modifier,
    onRescan: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val reduced = LocalPrototypeMotion.current.reduced
    var appeared by remember(reduced) { mutableStateOf(reduced) }
    LaunchedEffect(reduced) { appeared = true }
    val appear by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = if (reduced) snap() else tween(OreachMotion.sheetMs, easing = OreachMotion.spring),
        label = "scan-sheet",
    )
    val canLogin = result !is ScanResult.Desktop || loggedInName != null
    Column(
        modifier = modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 18.dp)
            .fillMaxWidth()
            .semantics { dialog(); contentDescription = "扫描结果" }
            .graphicsLayer {
                translationY = (1f - appear) * 46.dp.toPx()
                alpha = appear.coerceIn(0f, 1f)
            }
            .clip(RoundedCornerShape(30.dp))
            .background(OreachTheme.colors.dialog)
            .padding(top = 24.dp, bottom = 20.dp)
            .padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            when (result) {
                is ScanResult.Server -> "扫到服务器登录码"
                is ScanResult.Desktop -> "扫到电脑端登录码"
            },
            style = TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = OreachTheme.colors.onSurface,
            ),
        )
        Spacer(Modifier.height(18.dp))

        when (result) {
            is ScanResult.Server -> ResultRow(
                icon = "srv",
                color = OreachTheme.colors.srcServer,
                title = result.code.name,
                sub = scanHostOf(result.code.url),
            )
            is ScanResult.Desktop -> ResultRow(
                icon = "win",
                color = Color(0xFF3B82F6),
                title = result.code.name,
                sub = if (loggedInName != null) "将登录为 $loggedInName" else "手机上还没有登录",
            )
        }

        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetButton(
                label = if (result is ScanResult.Server) "重新扫描" else "取消",
                primary = false,
                modifier = Modifier.weight(1f),
                onClick = if (result is ScanResult.Server) onRescan else onCancel,
            )
            SheetButton(
                label = when {
                    result is ScanResult.Server -> "添加服务器"
                    canLogin -> "确认登录"
                    else -> "去登录"
                },
                primary = true,
                modifier = Modifier.weight(1f),
                onClick = onConfirm,
            )
        }
    }
}

@Composable
private fun ResultRow(icon: String, color: Color, title: String, sub: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(OreachTheme.colors.let { if (it.isDark) it.surface3 else it.surface2 })
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SourceSquare(color = color, size = 34.dp, iconSize = 17.dp, icon = icon)
        Column(Modifier.weight(1f)) {
            BasicText(
                title,
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = OreachTheme.colors.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                sub,
                style = TextStyle(fontSize = 12.5.sp, color = OreachTheme.colors.onSurface2),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SheetButton(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.height(50.dp),
        shape = RoundedCornerShape(15.dp),
        color = if (primary) OreachTheme.colors.primary else OreachTheme.colors.surface3,
        pressedScale = 0.97f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BasicText(
                label,
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (primary) Color.White else OreachTheme.colors.onSurface,
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }
}

private fun scanHostOf(url: String): String {
    val withoutScheme = url.substringAfter("://", url)
    return withoutScheme.substringBefore('/')
}
