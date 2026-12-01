// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
fun RemoteWindow(model: DesktopModel) {
    val c = OreachTheme.colors
    val palette = desktopPalette()
    val s = model.session ?: return
    val level = model.level(model.sessionLatency())
    val levelColor = when (level) { "good" -> c.good; "fair" -> c.fair; "poor" -> c.poor; else -> c.off }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().height(42.dp).background(palette.sideBg).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(18.dp).clip(RoundedCornerShape(5.dp)).background(Brush.linearGradient(listOf(Color(0xFF3482FF), Color(0xFF8B6CFF)))))
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                    .background(palette.mainBg)
                    .padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DIcon("shield", 15.dp, c.onSurface, 1.8f)
                DTxt(s.name, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                DIconButton("close", onClick = { model.endSession() }, size = 24.dp, iconSize = 13.dp, tint = c.onSurface2)
            }
            Spacer(Modifier.width(2.dp))
            DIconButton("plus", onClick = { model.showToast("「新建标签」暂未开放") }, size = 24.dp, iconSize = 16.dp, tint = c.onSurface2)
            Row(
                Modifier.padding(start = 6.dp).guide(GuideTargetIds.SESSION_NET),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DBars(level, levelColor)
                DTxt(model.durationText(s.start), color = c.onSurface2, size = 13.sp)
            }
            Spacer(Modifier.weight(1f))
            DIconButton("mic", onClick = { model.showToast("「语音」暂未开放") }, size = 34.dp, iconSize = 18.dp)
            Row(
                Modifier
                    .height(30.dp)
                    .guide(GuideTargetIds.SESSION_CC)
                    .clip(RoundedCornerShape(9.dp))
                    .background(c.surface)
                    .clickable { model.openPopover(DesktopPopoverKind.ControlCenter) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DIcon("sliders", 17.dp, c.onSurface, 1.7f)
                DTxt("控制中心", size = 13.sp)
            }
            Row {
                Box(Modifier.size(44.dp, 42.dp).clickable { model.minimizeSession() }, contentAlignment = Alignment.Center) { DIcon("min", 14.dp, c.onSurface, 1.6f) }
                Box(Modifier.size(44.dp, 42.dp), contentAlignment = Alignment.Center) { DIcon("max", 13.dp, c.onSurface, 1.6f) }
                Box(Modifier.size(44.dp, 42.dp).clickable { model.endSession() }, contentAlignment = Alignment.Center) { DIcon("close", 14.dp, c.onSurface, 1.6f) }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            DArt(Modifier.fillMaxSize(), shot = true)
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(Color(0xB814161E)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                repeat(5) { i ->
                    Box(
                        Modifier
                            .padding(horizontal = 5.dp)
                            .size(22.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (i == 0) Color(0xFF3B82F6) else Color(0xBFFFFFFF)),
                    )
                }
                Spacer(Modifier.weight(1f))
                DTxt(clockText(model.nowMillis), color = Color.White, size = 12.sp, modifier = Modifier.padding(end = 14.dp))
            }
            Column(
                Modifier
                    .align(Alignment.BottomEnd)
                    .guide(GuideTargetIds.SESSION_STATS)
                    .padding(end = 14.dp, bottom = 54.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x8C000000))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                val stats = listOf(
                    model.durationText(s.start),
                    "UDP ${if (s.relay) "中转" else "打洞直连"}",
                    s.path.name,
                    "${s.fps} fps",
                    model.sessionMbps(),
                    "${model.sessionLatency() ?: 48} ms",
                    "0.0% loss",
                    s.res,
                )
                stats.forEach { line ->
                    DTxt(line, color = Color(0xFFE5E7EB), size = 12.sp, family = FontFamily.Monospace, lineHeight = 18.5.sp)
                }
            }
        }
    }
}

private fun clockText(now: Long): String {
    val total = (now / 1000) % 86400
    val h = ((total / 3600 + 8) % 24).toInt()
    val m = ((total / 60) % 60).toInt()
    return "$h:" + m.toString().padStart(2, '0')
}

@Composable
fun ControlCenterPopover(model: DesktopModel) {
    val c = OreachTheme.colors
    var sub by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().clickable { model.popover = null })
        Row(
            Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val currentSub = sub
            if (currentSub != null) {
                Column(
                    Modifier
                        .width(270.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.dialog)
                        .clickable { }
                        .padding(6.dp),
                ) {
                    ControlSubMenu(model, currentSub, currentSub)
                }
            }
            Column(
                Modifier
                    .width(230.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.dialog)
                    .clickable { }
                    .padding(6.dp),
            ) {
                val s = model.session ?: return@Column
                ControlMenuRow("route", "线路", s.path.name, sub == "route", GuideTargetIds.CC_ROUTE) { sub = if (sub == "route") null else "route" }
                ControlMenuRow("image", "画质", if (s.qmode == "custom") "${s.bitrate} Mbps" else s.quality, sub == "image", GuideTargetIds.CC_IMAGE) { sub = if (sub == "image") null else "image" }
                ControlMenuRow("window", "窗口", s.view, sub == "window") { sub = if (sub == "window") null else "window" }
                ControlMenuRow("volume", "声音", null, sub == "volume") { sub = if (sub == "volume") null else "volume" }
                ControlMenuRow("shield", "安全", null, sub == "shield") { sub = if (sub == "shield") null else "shield" }
                ControlMenuRow("cube", "工具", null, sub == "tools") { sub = if (sub == "tools") null else "tools" }
                PopoverItem("expand", "全屏", "Ctrl+Alt+F") { model.showToast("「全屏」暂未开放") }
                Box(Modifier.guide(GuideTargetIds.CC_MIN)) {
                    PopoverItem("min", "最小化到后台") { model.minimizeSession() }
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp).height(1.dp).background(c.divider))
                PopoverItem("exit", "退出远控", danger = true) { model.endSession() }
            }
        }
    }
}

@Composable
private fun ControlMenuRow(
    icon: String,
    label: String,
    end: String?,
    open: Boolean,
    guideId: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier)
            .clip(RoundedCornerShape(9.dp))
            .background(if (open || hovered) c.dialogPressed else Color.Transparent)
            .hoverable(source)
            .clickable(source, null, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DIcon(icon, 18.dp, c.onSurface, 1.7f)
        DTxt(label, modifier = Modifier.weight(1f), size = 14.sp)
        if (end != null) DTxt(end, color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DIcon("chev-r", 14.dp, c.onSurface2, 2f)
    }
}

@Composable
private fun ControlSubMenu(model: DesktopModel, key: String, sub: String) {
    val c = OreachTheme.colors
    val s = model.session ?: return
    when (key) {
        "route" -> {
            val lines = model.sessionLines()
            if (lines.isEmpty()) {
                DTxt("这次经 ${s.path.name}（${s.path.label}）连接，线路由服务器决定", modifier = Modifier.padding(10.dp), color = c.onSurface2, size = 12.5.sp)
            } else {
                DTxt("${if (s.relay) "当前走中转" else "当前打洞直连"}，选一条换过去", modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp), color = c.onSurface2, size = 12.sp)
                lines.forEach { l ->
                    ControlCheckRow(l.name, l.id == s.lineId) { model.switchSessionLine(l.id) }
                }
            }
        }
        "image" -> {
            val custom = s.qmode == "custom"
            listOf("自动（高清）", "原画", "超清", "高清").forEach { q ->
                ControlCheckRow(q, !custom && s.quality == q) { model.session = s.copy(quality = q, qmode = "preset") }
            }
            ControlCheckRow("自定义码率", custom, end = "${s.bitrate} Mbps", keepOwn = true) {
                model.session = s.copy(qmode = "custom")
            }
            DSlider(
                value = model.posOfBitrate(s.bitrate) / 100f,
                onChange = { p ->
                    val b = model.bitrateOf(p * 100f)
                    model.session = (model.session ?: s).copy(qmode = "custom", bitrate = b)
                },
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 8.dp),
            )
            Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp).height(1.dp).background(c.divider))
            listOf(144, 90, 60, 30).forEach { f ->
                ControlCheckRow("$f 帧", s.fps == f) { model.session = (model.session ?: s).copy(fps = f) }
            }
        }
        "window" -> {
            listOf("自适应", "实际大小 1:1", "小窗模式").forEach { v ->
                ControlCheckRow(v, s.view == v) { model.session = (model.session ?: s).copy(view = v) }
            }
        }
        "volume" -> {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DIcon("volume", 16.dp, c.onSurface, 1.7f)
                DTxt("音量", size = 14.sp)
                DTxt("${s.volume}", modifier = Modifier.weight(1f), color = c.onSurface2, size = 12.5.sp, align = TextAlign.End)
            }
            DSlider(value = s.volume / 100f, onChange = { model.session = (model.session ?: s).copy(volume = (it * 100).toInt()) }, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
        }
        "shield" -> {
            ControlCheckRow("远控结束后被控端自动锁屏", model.prefs.lockAfter) { model.prefs = model.prefs.copy(lockAfter = !model.prefs.lockAfter) }
            ControlCheckRow("被控端静音运行", model.prefs.mute) { model.prefs = model.prefs.copy(mute = !model.prefs.mute) }
            ControlCheckRow("防窥：关闭被控端显示屏", model.prefs.privacy) { model.prefs = model.prefs.copy(privacy = !model.prefs.privacy) }
        }
        else -> {
            PopoverItem("folder", "文件传输") { model.showToast("「文件传输」暂未开放") }
            PopoverItem("play", "启用观看模式") { model.showToast("「观看模式」暂未开放") }
        }
    }
}

@Composable
private fun ControlCheckRow(label: String, on: Boolean, end: String? = null, keepOwn: Boolean = false, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().height(38.dp).clickable(onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) {
            if (on) DIcon("check", 16.dp, c.primary, 2.2f)
        }
        DTxt(label, modifier = Modifier.weight(1f), size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (end != null) DTxt(end, color = c.onSurface2, size = 12.5.sp)
    }
}
