// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.guideTarget

fun formatRemoteDuration(totalSeconds: Long): String {
    val t = totalSeconds.coerceAtLeast(0)
    val h = t / 3600
    val m = (t / 60) % 60
    val s = t % 60
    return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
}

/** 右侧工具条：操作 / 键盘 / 显示桌面 / 展示所有窗口。 */
@Composable
fun RemoteRail(
    panelOpen: Boolean,
    keyboardOpen: Boolean,
    tasksOpen: Boolean,
    onOps: () -> Unit,
    onKeyboard: () -> Unit,
    onShowDesktop: () -> Unit,
    onTasks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(72.dp)
            .fillMaxHeight()
            .background(RemotePalette.rail)
            .border(1.dp, Color.White.copy(alpha = 0.06f)),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailItem("sliders", "操作", panelOpen, onOps)
        RailItem("keyboard", "键盘", keyboardOpen, onKeyboard)
        RailItem("desk", "显示桌面", false, onShowDesktop)
        RailItem("grid", "展示所有窗口", tasksOpen, onTasks)
    }
}

@Composable
private fun RailItem(icon: String, label: String, on: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Glyph(
            icon,
            24.dp,
            if (on) RemotePalette.blue else RemotePalette.white86,
            1.7f,
            modifier = Modifier.graphicsLayer {
                scaleX = if (on) 1.12f else 1f
                scaleY = if (on) 1.12f else 1f
            },
        )
        BasicText(
            label,
            style = TextStyle(
                fontSize = 10.5.sp,
                color = if (on) RemotePalette.blue else RemotePalette.white86,
            ),
        )
    }
}

/** 工具条自动隐藏后只剩这个小圆钮。 */
@Composable
fun RemoteFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.size(46.dp),
        shape = CircleShape,
        color = Color(0xC724242A),
        pressedScale = 0.92f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Glyph("sliders", 22.dp, Color.White, 1.8f)
        }
    }
}

@Composable
fun RemoteFullscreenHandle(onClick: () -> Unit, modifier: Modifier = Modifier) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.width(22.dp).height(56.dp),
        shape = RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp),
        color = Color(0xB828282E),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Glyph("chev-l", 18.dp, Color.White, 2.4f)
        }
    }
}

@Composable
fun RemoteSignalBars(level: Int, modifier: Modifier = Modifier, height: Int = 10) {
    val color = when (level) {
        3 -> RemotePalette.green
        2 -> RemotePalette.orange
        1 -> RemotePalette.red
        else -> Color.White.copy(alpha = 0.3f)
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        repeat(3) { index ->
            Box(
                Modifier
                    .width(2.5.dp)
                    .height((height * (0.45f + index * 0.28f)).dp)
                    .background(
                        if (index < level) color else Color.White.copy(alpha = 0.22f),
                        RoundedCornerShape(1.dp),
                    ),
            )
        }
    }
}

private fun latencyLevel(ms: Int): Int = when {
    ms <= 60 -> 3
    ms <= 120 -> 2
    else -> 1
}

@Composable
fun RemoteSignalTimer(elapsedSeconds: Long, latencyMs: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RemoteSignalBars(latencyLevel(latencyMs))
        BasicText(
            formatRemoteDuration(elapsedSeconds),
            style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f), fontFamily = FontFamily.Monospace),
        )
    }
}

private fun formatOneDecimal(value: Float): String {
    val tenths = (value * 10f).toInt()
    return "${tenths / 10}.${tenths % 10}"
}

/** 右下角性能数据：线路、帧率、码率、延迟、丢包、分辨率。 */
@Composable
fun RemotePerformanceStats(
    state: RemoteSessionState,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    withBackground: Boolean = true,
) {
    val info = state.info
    val actualMbps = if (info.qualityMode == RemoteQualityMode.CUSTOM) {
        info.bitrateMbps * 0.45f
    } else {
        6.4f
    }
    val text = buildString {
        append(formatRemoteDuration(state.elapsedSeconds)).append('\n')
        append(if (info.relay) "UDP 中转" else "UDP 打洞直连").append('\n')
        append(info.path.name).append('\n')
        append(info.fps).append(" fps").append('\n')
        append(formatOneDecimal(actualMbps)).append(" Mbps").append('\n')
        append(info.currentLatency).append(" ms").append('\n')
        append("0.0% loss").append('\n')
        append(info.resolution)
        if (compact) append("\nWi-Fi")
    }
    BasicText(
        text,
        modifier = modifier
            .then(
                if (withBackground) {
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                } else {
                    Modifier
                },
            ),
        style = TextStyle(
            fontSize = if (compact) 10.5.sp else 12.sp,
            lineHeight = if (compact) 17.sp else 19.sp,
            fontFamily = FontFamily.Monospace,
            color = if (compact) Color.White.copy(alpha = 0.8f) else Color(0xFFE5E7EB),
        ),
    )
}

/** 桌面端远控窗口的标题栏。 */
@Composable
fun DesktopRemoteTitleBar(
    state: RemoteSessionState,
    controlCenterOpen: Boolean,
    onToggleControlCenter: () -> Unit,
    onExit: () -> Unit,
    onMinimize: () -> Unit,
    modifier: Modifier = Modifier,
    guideTargets: GuideTargets? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .background(Color(0xFF17191E))
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SourceSquare(RemotePalette.blue, size = 22.dp, iconSize = 13.dp)
        Row(
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                .background(Color(0xFF101114))
                .padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Glyph("shield", 15.dp, Color.White, 1.8f)
            BasicText(
                state.info.name,
                style = TextStyle(fontSize = 13.sp, color = Color.White),
            )
            OreachIconButton(
                icon = "close",
                onClick = onExit,
                size = 24.dp,
                tint = Color.White.copy(alpha = 0.55f),
                stroke = 2f,
            )
        }
        OreachIconButton(
            icon = "plus",
            onClick = {},
            size = 24.dp,
            tint = Color.White.copy(alpha = 0.55f),
            stroke = 2f,
        )
        Spacer(Modifier.width(2.dp))
        Box(
            Modifier.then(
                if (guideTargets != null) {
                    Modifier.guideTarget(guideTargets, GuideTargetIds.SESSION_NET)
                } else {
                    Modifier
                },
            ),
        ) {
            RemoteSignalTimer(state.elapsedSeconds, state.info.currentLatency)
        }
        Spacer(Modifier.weight(1f))
        OreachIconButton(icon = "mic", onClick = {}, size = 30.dp, tint = Color.White.copy(alpha = 0.8f), stroke = 1.7f)
        SinkBox(
            onClick = onToggleControlCenter,
            modifier = Modifier
                .height(30.dp)
                .then(
                    if (guideTargets != null) {
                        Modifier.guideTarget(guideTargets, GuideTargetIds.SESSION_CC)
                    } else {
                        Modifier
                    },
                ),
            shape = RoundedCornerShape(9.dp),
            color = if (controlCenterOpen) Color(0xFF343434) else Color(0xFF242424),
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Glyph("sliders", 17.dp, Color.White, 1.7f)
                BasicText("控制中心", style = TextStyle(fontSize = 13.sp, color = Color.White))
            }
        }
        Row {
            WindowControl("min", onMinimize)
            WindowControl("max", {})
            WindowControl("close", onExit)
        }
    }
}

@Composable
private fun WindowControl(icon: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp, 42.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, if (icon == "max") 13.dp else 14.dp, Color.White.copy(alpha = 0.85f), 1.6f)
    }
}

data class ControllerInfo(
    val name: String,
    val path: String,
    val durationSeconds: Long,
    val local: Boolean = false,
)

/** 设备页上的「被控中」横幅。 */
@Composable
fun ControlledByBanner(
    deviceName: String,
    controllers: List<ControllerInfo>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDisconnectOne: (ControllerInfo) -> Unit,
    onDisconnectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (controllers.isEmpty()) return
    val others = controllers.filterNot { it.local }.map { it.name }
    val who = if (controllers.first().local) {
        if (others.isEmpty()) "本机" else "本机和 ${others.joinToString("、")}"
    } else {
        others.joinToString("、")
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RemotePalette.blue.copy(alpha = 0.11f))
            .border(1.dp, RemotePalette.blue.copy(alpha = 0.32f), RoundedCornerShape(16.dp)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 14.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Glyph("cast", 20.dp, RemotePalette.blue, 1.8f)
            Column(Modifier.weight(1f)) {
                BasicText("被控中", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RemotePalette.blue))
                BasicText(
                    "$who 正在控制$deviceName",
                    style = TextStyle(fontSize = 13.sp, color = RemotePalette.blue.copy(alpha = 0.7f)),
                )
            }
            SinkBox(
                onClick = onDisconnectAll,
                modifier = Modifier.height(30.dp),
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF242424),
            ) {
                Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    BasicText("断开所有远控", style = TextStyle(fontSize = 13.sp, color = Color.White))
                }
            }
            OreachIconButton(
                icon = if (expanded) "chev-u" else "chev-d",
                onClick = onToggle,
                size = 30.dp,
                tint = RemotePalette.blue,
                stroke = 2f,
            )
        }
        if (expanded) {
            Column(Modifier.padding(start = 44.dp, end = 14.dp, bottom = 6.dp)) {
                controllers.forEach { controller ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            if (controller.local) "本机" else controller.name,
                            style = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = Color.White),
                        )
                        Spacer(Modifier.width(10.dp))
                        BasicText(
                            "经 ${controller.path} · ${formatRemoteDuration(controller.durationSeconds)}",
                            modifier = Modifier.weight(1f),
                            style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
                        )
                        BasicText(
                            "断开",
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onDisconnectOne(controller) },
                            style = TextStyle(fontSize = 13.sp, color = RemotePalette.blue),
                        )
                    }
                }
            }
        }
    }
}

/** 回到应用后的悬浮小窗。 */
@Composable
fun RemotePipCard(
    name: String,
    elapsedSeconds: Long,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SinkBox(
        onClick = onRestore,
        modifier = modifier.width(176.dp).height(99.dp),
        shape = RoundedCornerShape(14.dp),
        color = Color.Black,
        pressedScale = 0.97f,
    ) {
        Box(Modifier.fillMaxSize()) {
            RemoteDesktopThumbnail(Modifier.fillMaxSize())
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                        ),
                    )
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GlowDot(RemotePalette.green, 6.dp)
                BasicText(name, style = TextStyle(fontSize = 11.sp, color = Color.White))
                Spacer(Modifier.weight(1f))
                BasicText(
                    formatRemoteDuration(elapsedSeconds),
                    style = TextStyle(fontSize = 11.sp, color = Color.White, fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}

@Composable
fun RemoteCover(onRestore: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x99060A18)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Glyph("cast", 40.dp, Color.White, 1.5f)
        Spacer(Modifier.height(12.dp))
        BasicText("已建立远程连接", style = TextStyle(fontSize = 14.sp, color = Color.White))
        Spacer(Modifier.height(12.dp))
        SinkBox(
            onClick = onRestore,
            modifier = Modifier.height(38.dp),
            shape = RoundedCornerShape(19.dp),
            color = RemotePalette.blue,
        ) {
            Box(Modifier.padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                BasicText("回到远控", style = TextStyle(fontSize = 14.sp, color = Color.White))
            }
        }
    }
}

/** 小窗与桌面窗口共用的缩略桌面，不依赖图片资源。 */
@Composable
fun RemoteDesktopThumbnail(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(RemotePalette.wallA, RemotePalette.wallB),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
        )
        drawCircle(
            color = Color(0x333482FF),
            radius = size.minDimension * 0.55f,
            center = Offset(size.width * 0.78f, size.height * 0.18f),
        )
        drawRect(
            color = Color(0x22FFFFFF),
            topLeft = Offset(size.width * 0.08f, size.height * 0.62f),
            size = Size(size.width * 0.38f, size.height * 0.06f),
        )
        drawRect(
            color = Color(0x14FFFFFF),
            topLeft = Offset(size.width * 0.08f, size.height * 0.72f),
            size = Size(size.width * 0.52f, size.height * 0.05f),
        )
        drawRect(
            color = Color(0xB314161E),
            topLeft = Offset(0f, size.height * 0.9f),
            size = Size(size.width, size.height * 0.1f),
        )
    }
}
