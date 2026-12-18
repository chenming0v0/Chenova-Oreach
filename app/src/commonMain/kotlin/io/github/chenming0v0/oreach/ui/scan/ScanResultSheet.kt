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
import androidx.compose.ui.draw.shadow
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
    desktopPreview: ScanDesktopPreview?,
    desktopApproving: Boolean,
    desktopLoginAvailable: Boolean,
    desktopNotice: String?,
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
    val desktop = result is ScanResult.Desktop
    val needsLogin = desktop && desktopLoginAvailable && loggedInName == null
    val canConfirm = !desktop || (desktopLoginAvailable && !desktopApproving && (needsLogin || desktopPreview != null))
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
            .shadow(30.dp, RoundedCornerShape(30.dp))
            .clip(RoundedCornerShape(30.dp))
            .background(OreachTheme.colors.dialog)
            .padding(top = 24.dp, bottom = 20.dp)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            when (result) {
                is ScanResult.Server -> "扫到服务器登录码"
                is ScanResult.Desktop -> "扫到电脑端登录码"
            },
            style = TextStyle(
                fontFamily = OreachTheme.type.fontFamily,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = OreachTheme.colors.onSurface,
            ),
        )
        Spacer(Modifier.height(16.dp))

        when (result) {
            is ScanResult.Server -> ResultRow(
                icon = "srv",
                color = OreachTheme.colors.srcServer,
                title = result.code.name,
                sub = scanHostOf(result.code.url),
                iconSize = 18.dp,
                squareSize = 30.dp,
            )
            is ScanResult.Desktop -> {
                ResultRow(
                    icon = "win",
                    color = OreachTheme.colors.primary,
                    title = desktopPreview?.deviceName ?: "电脑端登录",
                    iconSize = 16.dp,
                    squareSize = 34.dp,
                    sub = when {
                        desktopPreview != null -> "将登录为 ${desktopPreview.username}"
                        needsLogin -> "请先登录官方账号，再扫描电脑上的二维码"
                        desktopNotice != null -> "未能读取登录请求"
                        else -> "正在读取电脑信息…"
                    },
                )
                if (desktopPreview != null) BasicText(
                    "核对码 ${desktopPreview.verificationCode}，请与电脑上的核对码核对后确认。",
                    modifier = Modifier.padding(top = 10.dp),
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = OreachTheme.colors.onSurface, textAlign = TextAlign.Center),
                )
                desktopNotice?.let { message ->
                    BasicText(message, modifier = Modifier.padding(top = 8.dp),
                        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = OreachTheme.colors.poor, textAlign = TextAlign.Center))
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetButton(
                label = if (!desktop || desktopNotice != null) "重新扫描" else "取消",
                primary = false,
                modifier = Modifier.weight(1f),
                enabled = !desktopApproving,
                onClick = if (!desktop || desktopNotice != null) onRescan else onCancel,
            )
            SheetButton(
                label = when {
                    result is ScanResult.Server -> "添加服务器"
                    desktopApproving -> "确认中…"
                    needsLogin -> "去登录"
                    else -> "确认登录"
                },
                primary = true,
                modifier = Modifier.weight(1f),
                enabled = canConfirm,
                onClick = onConfirm,
            )
        }
    }
}

@Composable
private fun ResultRow(icon: String, color: Color, title: String, sub: String, iconSize: androidx.compose.ui.unit.Dp, squareSize: androidx.compose.ui.unit.Dp) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(OreachTheme.colors.let { if (it.isDark) it.surface3 else it.surface2 })
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SourceSquare(color = color, size = squareSize, iconSize = iconSize, icon = icon)
        Column(Modifier.weight(1f)) {
            BasicText(
                title,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = OreachTheme.colors.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                sub,
                modifier = Modifier.padding(top = 3.dp),
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = OreachTheme.colors.onSurface2),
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
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    SinkBox(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(50.dp),
        shape = RoundedCornerShape(16.dp),
        color = when {
            primary && !enabled -> OreachTheme.colors.primaryDisabled
            primary -> OreachTheme.colors.primary
            else -> OreachTheme.colors.surface3
        },
        pressedScale = OreachMotion.buttonScale,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BasicText(
                label,
                style = TextStyle(
                    fontFamily = OreachTheme.type.fontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = when {
                        primary && !enabled -> Color.White.copy(alpha = .72f)
                        primary -> Color.White
                        !enabled -> OreachTheme.colors.onSurface3
                        else -> OreachTheme.colors.onSurface
                    },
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
