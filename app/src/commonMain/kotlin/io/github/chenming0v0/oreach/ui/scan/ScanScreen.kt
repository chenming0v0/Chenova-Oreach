// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.SinkBox
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

/** 识别结果由宿主传入；仅在用户确认后继续，不用计时器生成成功。 */
@Composable
fun ScanScreen(
    result: ScanResult? = null,
    loggedInName: String? = null,
    notice: String? = null,
    cameraContent: @Composable (Modifier) -> Unit = {},
    onClose: () -> Unit = {},
    onRescan: () -> Unit = {},
    onNeedLogin: () -> Unit = {},
    onConfirmedServer: (ScanServerCode) -> Unit = {},
    onConfirmedDesktop: (ScanDesktopCode) -> Unit = {},
    onUnavailableTool: (String) -> Unit = {},
    desktopPreview: ScanDesktopPreview? = null,
    desktopApproving: Boolean = false,
    desktopLoginAvailable: Boolean = false,
) {
    val tools = LocalScanTools.current
    val reduced = LocalPrototypeMotion.current.reduced
    val entrance = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(entrance) { if (!reduced) entrance.animateTo(1f, tween(300, easing = OreachMotion.out)) }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = entrance.value }.drawBehind {
        val center = Offset(size.width * .5f, size.height * .4f)
        val radius = size.height * .7f
        val stretch = size.width * 1.2f / radius
        scale(scaleX = stretch, scaleY = 1f, pivot = center) {
            drawRect(
                Brush.radialGradient(0f to Color(0xFF1D2434), .6f to Color(0xFF0B0D13), 1f to Color(0xFF050609), center = center, radius = radius),
                topLeft = Offset(center.x * (1f - 1f / stretch), 0f),
                size = Size(size.width / stretch, size.height),
            )
        }
    }) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                BasicText("扫一扫", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White))
                SinkBox(onClick = onClose, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp).size(40.dp)
                    .semantics { contentDescription = "返回" },
                    shape = CircleShape, color = Color.Transparent) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Glyph("chev-l", 26.dp, Color.White, 2f) }
                }
            }
            Spacer(Modifier.height(84.dp))
            ScanViewfinder(result != null, cameraContent)
            BasicText("服务器登录码、电脑上的登录码都能扫", Modifier.padding(top = 28.dp),
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, color = Color.White.copy(alpha = .72f)))
            notice?.takeUnless { result is ScanResult.Desktop }?.let {
                BasicText(it, Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White.copy(alpha = .8f), textAlign = TextAlign.Center))
            }
            Spacer(Modifier.weight(1f))
            if (result == null) Row(horizontalArrangement = Arrangement.spacedBy(76.dp)) {
                ScanTool("bolt", "手电筒", tools?.let { if (it.torchOn) "已开启" else "已关闭" }) {
                    if (tools != null) tools.toggleTorch() else onUnavailableTool("手电筒")
                }
                ScanTool("image", "相册") {
                    if (tools != null) tools.pickImage() else onUnavailableTool("相册")
                }
            }
            Spacer(Modifier.height(76.dp))
        }
        result?.let { found ->
            ScanSheet(found, loggedInName, Modifier.align(Alignment.BottomCenter), onRescan, onClose,
                desktopPreview, desktopApproving, desktopLoginAvailable, notice) {
                when (found) {
                    is ScanResult.Server -> onConfirmedServer(found.code)
                    is ScanResult.Desktop -> if (loggedInName == null) onNeedLogin() else onConfirmedDesktop(found.code)
                }
            }
        }
    }
}

@Composable
private fun ScanTool(icon: String, label: String, state: String? = null, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        SinkBox(onClick = onClick, modifier = Modifier.size(54.dp).semantics { contentDescription = label; state?.let { stateDescription = it } },
            shape = CircleShape, color = Color.White.copy(alpha = if (state == "已开启") .22f else .13f)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Glyph(icon, 22.dp, Color.White, 1.7f) }
        }
        BasicText(label, Modifier.padding(top = 8.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = Color.White.copy(alpha = .8f)))
    }
}
