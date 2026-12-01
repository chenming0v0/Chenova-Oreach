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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.ui.integration.*

@Composable
fun DevicePage(model: DesktopModel, d: DesktopDevice) {
    val c = OreachTheme.colors
    val on = d.online
    val phone = d.os == "android"
    val mine = model.isMineControlled(d)
    DPageColumn {
        Row(
            Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (on) c.good.copy(alpha = 0.14f) else c.surface2)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) c.good else c.off))
                DTxt(if (on) "在线" else "离线", color = if (on) c.good else c.onSurface2, size = 13.sp, weight = FontWeight.Medium)
            }
            DTxt(d.name, modifier = Modifier.weight(1f), size = 28.sp, weight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.guide(GuideTargetIds.DEVICE_MORE).desktopAnchor(model, DesktopPopoverKind.DeviceMenu, d.id)) {
                DIconButton("more", onClick = { model.openPopover(DesktopPopoverKind.DeviceMenu, d.id) }, iconSize = 22.dp, tint = c.onSurface)
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DTxt(d.did, modifier = Modifier.weight(1f), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            DeviceTags(model, d)
        }
        if (mine) ControlledBar(model, d)
        Column(Modifier.fillMaxWidth().prototypeEnter(1, PrototypeEnter.Push, d.id).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            ScreenCard(model, d, mine)
            Row(Modifier.fillMaxWidth().guide(GuideTargetIds.DEVICE_TOOLS).padding(horizontal = 6.dp, vertical = 4.dp)) {
                val tools: List<Triple<String, String, String>> = if (phone) {
                    listOf(Triple("files", "folder", "文件传输"), Triple("view", "play", "观看模式"))
                } else if (mine) {
                    listOf(Triple("files", "folder", "文件传输"), Triple("term", "terminal", "终端"), Triple("restart", "restart", "重启"), Triple("port", "port", "端口映射"))
                } else {
                    listOf(Triple("files", "folder", "文件传输"), Triple("view", "play", "观看模式"), Triple("term", "terminal", "终端"), Triple("port", "port", "端口映射"))
                }
                tools.forEachIndexed { index, (key, icon, label) ->
                    if (index > 0) {
                        Box(Modifier.padding(top = 16.dp, bottom = 16.dp).width(1.dp).height(18.dp).background(c.divider))
                    }
                    ToolButton(key, icon, label, Modifier.weight(1f), enabled = on) {
                        if (key == "view") model.openModal(ConnectRouteModal(d.id, key, null)) else model.unsupported(label)
                    }
                }
                Box(Modifier.padding(top = 16.dp, bottom = 16.dp).width(1.dp).height(18.dp).background(c.divider))
                DHoverBox(Modifier.width(56.dp).height(50.dp), onClick = { model.openModal(ToolsModal(d.id)) }) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { DIcon("grid", 19.dp, c.onSurface, 1.7f) }
                }
            }
        }
        if (!phone) QuickLaunch(model, d)
    }
}

@Composable
private fun ScreenCard(model: DesktopModel, d: DesktopDevice, mine: Boolean) {
    val c = OreachTheme.colors
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val on = d.online
    val connectable = on && !d.noShare && !mine
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            .then(if (connectable) Modifier.guide(GuideTargetIds.DEVICE_CONNECT) else Modifier)
            .hoverable(source)
            .clickable {
                when {
                    mine -> model.restoreSession()
                    !on -> model.showToast("设备离线，暂时连不上")
                    d.noShare -> model.showToast("该设备没有允许屏幕共享")
                    else -> model.openModal(ConnectRouteModal(d.id, "control", model.defaultPick(d)))
                }
            },
    ) {
        DArt(Modifier.fillMaxWidth().aspectRatio(16f / 9f), portrait = d.os == "android", shot = d.shot, dim = !on)
        val show = hovered || mine || !on || d.noShare
        if (show) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0x59000000)), contentAlignment = Alignment.Center) {
                when {
                    mine -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DIcon("cast", 40.dp, Color.White, 1.5f)
                        DTxt("已建立远程连接", color = Color.White, size = 15.sp, modifier = Modifier.padding(top = 10.dp, bottom = 12.dp))
                        Box(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(c.primary).padding(horizontal = 20.dp, vertical = 10.dp),
                        ) { DTxt("显示远控窗口", color = Color.White, size = 15.sp, weight = FontWeight.Medium) }
                    }
                    d.noShare -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DIcon("info", 18.dp, Color.White, 1.8f)
                        DTxt("该设备没有允许屏幕共享", color = Color.White, size = 15.sp)
                    }
                    !on -> DTxt("设备离线", color = Color.White, size = 15.sp)
                    else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DTxt("进入桌面", color = Color.White, size = 17.sp, weight = FontWeight.Medium)
                        DIcon("chev-r", 18.dp, Color.White, 2f)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolButton(key: String, icon: String, label: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    val c = OreachTheme.colors
    DHoverBox(
        modifier.height(50.dp),
        enabled = enabled,
        onClick = if (enabled) onClick else null,
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            DIcon(icon, 19.dp, if (enabled) c.onSurface else c.onSurface3, 1.7f)
            Spacer(Modifier.width(8.dp))
            DTxt(label, color = if (enabled) c.onSurface else c.onSurface3, size = 14.5.sp, maxLines = 1)
        }
    }
}

@Composable
private fun ControlledBar(model: DesktopModel, d: DesktopDevice) {
    val c = OreachTheme.colors
    val controllers = listOfNotNull(model.session?.takeIf { it.deviceId == d.id && model.snapshot.streaming })
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.primary.copy(alpha = 0.12f)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { model.restoreSession() }
                .padding(start = 16.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DIcon("cast", 20.dp, c.primary, 1.8f)
            Spacer(Modifier.width(10.dp))
            DTxt(if (model.snapshot.mode == UiSessionMode.View) "观看中" else "远控中", color = c.primary, size = 14.sp, weight = FontWeight.SemiBold)
            Box(Modifier.padding(horizontal = 10.dp).width(1.dp).height(14.dp).background(c.divider))
            DTxt(
                if (model.snapshot.mode == UiSessionMode.View) "本机正在观看此设备" else "本机正在控制此设备",
                modifier = Modifier.weight(1f), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface3)
                    .clickable { model.endSession("已断开所有远控") }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) { DTxt("断开所有远控", color = c.onSurface, size = 13.sp, weight = FontWeight.Medium) }
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { model.ctlOpen = !model.ctlOpen },
                contentAlignment = Alignment.Center,
            ) {
                DIcon(if (model.ctlOpen) "chev-u" else "chev-d", 18.dp, c.onSurface2, 2f)
            }
        }
        if (model.ctlOpen) {
            Column(Modifier.fillMaxWidth().padding(start = 44.dp, end = 14.dp, bottom = 6.dp)) {
                controllers.forEachIndexed { index, s ->
                    if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
                    Row(
                        Modifier.fillMaxWidth().height(42.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DTxt("本机（${model.localName}）", size = 13.5.sp, weight = FontWeight.Medium, maxLines = 1)
                        DTxt(
                            "经 " + s.path.name + (if (s.relay) " 中转" else "") + " · " + model.durationText(s.start),
                            modifier = Modifier.weight(1f),
                            color = c.onSurface2, size = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        DTxt(
                            "断开",
                            modifier = Modifier.clickable { model.endSession("已断开本机的远控") },
                            color = c.primary, size = 13.5.sp, weight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLaunch(model: DesktopModel, d: DesktopDevice) {
    val c = OreachTheme.colors
    val apps = model.apps[d.id] ?: emptyList()
    Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 26.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt("快速启动", size = 16.sp, weight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        if (apps.isNotEmpty()) {
            Row(Modifier.clickable { model.openModal(AppsModal(d.id)) }, verticalAlignment = Alignment.CenterVertically) {
                DIcon("grid", 15.dp, c.primary, 1.8f)
                Spacer(Modifier.width(4.dp))
                DTxt("应用管理", color = c.primary, size = 13.5.sp, weight = FontWeight.Medium)
            }
        }
    }
    if (apps.isEmpty()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surface)
                .clickable { model.openModal(AppsModal(d.id)) },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DIcon("plus", 26.dp, c.onSurface2, 1.8f)
                DTxt("添加应用", color = c.onSurface2, size = 13.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            apps.forEach { app ->
                Column(
                    Modifier
                        .width(88.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { model.openModal(ConnectRouteModal(d.id, "control", model.defaultPick(d))) }
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DAppIcon(app)
                    DTxt(app, modifier = Modifier.padding(top = 8.dp), size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Column(
                Modifier.width(88.dp).clip(RoundedCornerShape(14.dp)).clickable { model.openModal(AppsModal(d.id)) }.padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(c.surface),
                    contentAlignment = Alignment.Center,
                ) { DIcon("plus", 22.dp, c.onSurface2, 1.8f) }
                DTxt("添加", modifier = Modifier.padding(top = 8.dp), size = 13.sp)
            }
        }
    }
}
