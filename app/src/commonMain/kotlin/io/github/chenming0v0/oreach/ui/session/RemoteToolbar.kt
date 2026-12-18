// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion

fun formatRemoteDuration(totalSeconds: Long): String {
    val t = totalSeconds.coerceAtLeast(0)
    val h = t / 3600
    val m = (t / 60) % 60
    val s = t % 60
    return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
}

internal val PhoneRailWidth = 72.dp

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
    opsModifier: Modifier = Modifier,
    keyboardEnabled: Boolean = true,
    shortcutsEnabled: Boolean = true,
) {
    Column(
        modifier = modifier
            .width(PhoneRailWidth)
            .fillMaxHeight()
            .background(RemotePalette.rail)
            .drawBehind { drawRect(Color.White.copy(alpha = 0.06f), size = Size(1.dp.toPx(), size.height)) }
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailItem("sliders", "操作", panelOpen, onOps, opsModifier)
        RailItem("keyboard", "键盘", keyboardOpen, onKeyboard, enabled = keyboardEnabled)
        RailItem("desk", "显示桌面", false, onShowDesktop, enabled = shortcutsEnabled)
        RailItem("grid", "展示所有窗口", tasksOpen, onTasks, enabled = shortcutsEnabled)
    }
}

@Composable
private fun RailItem(icon: String, label: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val tint = if (!enabled) Color.White.copy(alpha = .34f) else if (on) RemotePalette.blue else RemotePalette.white86
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Glyph(
            icon,
            24.dp,
            tint,
            1.7f,
            modifier = Modifier,
        )
        BasicText(
            label,
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                fontSize = 10.5.sp,
                color = tint,
            ),
        )
    }
}

/** 工具条自动隐藏后只剩这个小圆钮。 */
@Composable
fun RemoteFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val reduced = LocalPrototypeMotion.current.reduced
    val entry = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(reduced) {
        if (reduced) entry.snapTo(1f) else entry.animateTo(1f, tween(500, easing = OreachMotion.spring))
    }
    SinkBox(
        onClick = onClick,
        modifier = modifier.size(46.dp).semantics { contentDescription = "操作" }.graphicsLayer {
            scaleX = .4f + .6f * entry.value
            scaleY = scaleX
            rotationZ = -90f * (1f - entry.value)
            alpha = entry.value.coerceIn(0f, 1f)
        }.shadow(8.dp, CircleShape).border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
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
        modifier = modifier.width(22.dp).height(56.dp).semantics { contentDescription = "显示工具条" },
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

private fun latencyLevel(ms: Int?): Int = when {
    ms == null -> 0
    ms <= 60 -> 3
    ms <= 120 -> 2
    else -> 1
}

@Composable
fun RemoteSignalTimer(elapsedSeconds: Long, latencyMs: Int?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RemoteSignalBars(latencyLevel(latencyMs))
        BasicText(
            formatRemoteDuration(elapsedSeconds),
            style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f), fontFamily = OreachTheme.type.monospace),
        )
    }
}

private fun formatOneDecimal(value: Float): String {
    val tenths = (value * 10f).toInt()
    return "${tenths / 10}.${tenths % 10}"
}

/** 会话画面上的线路、帧率、码率、延迟、丢包和分辨率。 */
@Composable
fun RemotePerformanceStats(
    state: RemoteSessionState,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    withBackground: Boolean = true,
) {
    val text = remoteStatisticsLines(state.info, state.runtime, state.statistics).joinToString("\n")
    BasicText(
        text,
        modifier = modifier
            .graphicsLayer { alpha = state.statsOpacityPercent(compact) / 100f }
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
            lineHeight = if (compact) 16.8.sp else 18.6.sp,
            fontFamily = OreachTheme.type.monospace,
            color = if (compact) Color.White else Color(0xFFE5E7EB),
        ),
    )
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
                BasicText("被控中", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RemotePalette.blue))
                BasicText(
                    "$who 正在控制$deviceName",
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = RemotePalette.blue.copy(alpha = 0.7f)),
                )
            }
            SinkBox(
                onClick = onDisconnectAll,
                modifier = Modifier.height(30.dp),
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF242424),
            ) {
                Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    BasicText("断开所有远控", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White))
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
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = Color.White),
                        )
                        Spacer(Modifier.width(10.dp))
                        BasicText(
                            "经 ${controller.path} · ${formatRemoteDuration(controller.durationSeconds)}",
                            modifier = Modifier.weight(1f),
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
                        )
                        BasicText(
                            "断开",
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onDisconnectOne(controller) },
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = RemotePalette.blue),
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
            Box(Modifier.fillMaxSize().background(RemotePalette.rail), contentAlignment = Alignment.Center) { Glyph("cast", 28.dp, Color.White) }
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
                BasicText(name, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.sp, color = Color.White))
                Spacer(Modifier.weight(1f))
                BasicText(
                    formatRemoteDuration(elapsedSeconds),
                    style = TextStyle(fontSize = 11.sp, color = Color.White, fontFamily = OreachTheme.type.monospace),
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
        BasicText("已建立远程连接", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White))
        Spacer(Modifier.height(12.dp))
        SinkBox(
            onClick = onRestore,
            modifier = Modifier.height(38.dp),
            shape = RoundedCornerShape(19.dp),
            color = RemotePalette.blue,
        ) {
            Box(Modifier.padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                BasicText("回到远控", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White))
            }
        }
    }
}
