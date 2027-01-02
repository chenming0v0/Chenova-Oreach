// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.ui.integration.*

internal val DesktopDevice.tailnetNode: Boolean get() = profileId == TAILSCALE_IDENTITY

// TS 同账号节点只能尝试握手。账号设备则必须明确处于接收连接的状态。
internal val DesktopDevice.canRequestControl: Boolean get() = !local && online &&
    (accepting == true || (tailnetNode && assistanceUnknown && accepting == null))

internal val DesktopDevice.controlLabel: String get() = when {
    tailnetNode && accepting == null -> "尝试连接"
    os == "android" -> "控制手机"
    os == "win" -> "进入桌面"
    else -> "连接设备"
}

internal val DesktopDevice.statusLabel: String get() = when {
    local -> if (online) "在线" else "准备中"
    !online -> seen ?: "离线"
    tailnetNode -> "组网在线"
    !canRequestControl -> "远控未就绪"
    else -> "在线"
}

internal fun DesktopDevice.connectionHint(snapshot: UiSnapshot): String? = when {
    local -> "这是本机，请在另一台设备上发起远控。"
    tailnetNode && !snapshot.tailscale.ready -> snapshot.localTailnetStatus()
    !tailnetNode && !snapshot.account.routeAllowed(profileId, snapshot.nowMillis / 1000) ->
        "本机账号暂不可用，请在「线路与登录」中检查登录状态。"
    !online -> "设备离线。请检查设备网络，打开辰夕易达后刷新。"
    tailnetNode && !canRequestControl -> when (snapshot.tailscale.peers.singleOrNull { it.id == did }?.sameAccount) {
        false -> "节点与本机使用不同的 Tailscale 账号，请检查两端登录的账号。"
        null -> "未确认同一 Tailscale 账号，请刷新节点信息或更新辰夕易达。"
        true -> "TS 节点信息不完整，请检查两端的组网状态后刷新。"
    }
    !canRequestControl && snapshot.assistanceProfiles().none { it.id == profileId } ->
        "本机的账号登记尚未就绪，请刷新或在「线路与登录」中检查账号。"
    !canRequestControl -> "设备在线，但尚未接收远控连接。请在对端打开辰夕易达后刷新。"
    tailnetNode && accepting == null -> TAILNET_PEER_READINESS
    os == "android" -> "如手机弹出系统提示，请在手机上允许共享屏幕。"
    else -> null
}

@Composable
fun DevicePage(model: DesktopModel, d: DesktopDevice) {
    val c = OreachTheme.colors
    val ready = d.online && (d.local || d.accepting == true)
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
                    .background(if (ready) c.good.copy(alpha = 0.16f) else c.surface3)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (ready) Box(Modifier.size(7.dp).clip(CircleShape).background(c.good))
                DTxt(d.statusLabel, color = if (ready) c.good else c.onSurface2, size = 13.sp)
            }
            DTxt(d.name, modifier = Modifier.weight(1f).semantics { heading() }, size = 28.sp, weight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val moreGuide = if (d.profileId != null && d.profileId != TAILSCALE_IDENTITY) GuideTargetIds.DEVICE_MORE_RENAME else GuideTargetIds.DEVICE_MORE
            Box(Modifier.guide(moreGuide).desktopAnchor(model, DesktopPopoverKind.DeviceMenu, d.id)) {
                DIconButton("more", onClick = { model.openPopover(DesktopPopoverKind.DeviceMenu, d.id) }, iconSize = 22.dp, tint = c.onSurface, label = "更多")
            }
            if (!d.local) {
                DSmallButton("画质设置", leadingIcon = "image") {
                    model.savedDevice(d.id)?.let { model.openModal(StreamSettingsModal(it)) }
                }
            }
        }
        DeviceTags(model, d, showCount = true, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp))
        if (d.local) {
            LocalDeviceConnections(model)
            return@DPageColumn
        }
        if (!mine) d.connectionHint(model.snapshot)?.let { hint ->
            DTxt(hint, color = c.onSurface2, size = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
        }
        if (mine) ControlledBar(model, d)
        Column(Modifier.fillMaxWidth().prototypeEnter(1, PrototypeEnter.Page, d.id).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            ScreenCard(model, d, mine)
            if (d.os != "win") {
                if (!mine && d.canRequestControl) {
                    ToolButton("play", "观看模式", Modifier.fillMaxWidth().guide(GuideTargetIds.DEVICE_TOOLS),
                        enabled = true, compact = false, stacked = false) { model.connectFromDetail(d, "view") }
                }
                return@Column
            }
            BoxWithConstraints(Modifier.fillMaxWidth().guide(GuideTargetIds.DEVICE_TOOLS).padding(horizontal = 6.dp, vertical = 4.dp)) {
                val compact = maxWidth < 460.dp
                val stacked = maxWidth < 350.dp
                Row(Modifier.fillMaxWidth()) {
                    val tools = if (mine) {
                        listOf(Triple("files", "folder", "文件传输"), Triple("term", "terminal", "终端"), Triple("restart", "restart", "重启"), Triple("port", "port", "端口映射"))
                    } else {
                        listOf(Triple("files", "folder", "文件传输"), Triple("view", "play", "观看模式"), Triple("term", "terminal", "终端"), Triple("port", "port", "端口映射"))
                    }
                    tools.forEachIndexed { index, (key, icon, label) ->
                        if (index > 0) Box(Modifier.align(Alignment.CenterVertically).size(1.dp, 18.dp).background(c.divider))
                        ToolButton(icon, label, Modifier.weight(1f), d.canRequestControl, compact, stacked) {
                            if (key == "view") model.connectFromDetail(d, key) else model.unsupported(label)
                        }
                    }
                    Box(Modifier.align(Alignment.CenterVertically).size(1.dp, 18.dp).background(c.divider))
                    DHoverBox(Modifier.width(if (compact) 36.dp else 56.dp).height(50.dp).semantics { contentDescription = "更多工具" },
                        onClick = { model.openModal(ToolsModal(d.id)) }) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { DIcon("grid", 19.dp, c.onSurface, 1.7f) }
                    }
                }
            }
        }
        if (d.os == "win") QuickLaunch(model, d)
    }
}

@Composable
private fun ScreenCard(model: DesktopModel, d: DesktopDevice, mine: Boolean) {
    val c = OreachTheme.colors
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val connectable = d.canRequestControl && !mine
    val visible = hovered || !connectable || d.os != "win"
    val duration = if (LocalPrototypeMotion.current.reduced) 0 else 200
    val zoom by animateFloatAsState(if (hovered && connectable && duration > 0) 1.045f else 1f, tween(duration), label = "device-preview")
    val shade by animateFloatAsState(if (visible) 1f else 0f, tween(duration), label = "device-controls")
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            .then(if (connectable) Modifier.guide(GuideTargetIds.DEVICE_CONNECT) else Modifier)
            .then(if (connectable) Modifier.semantics { contentDescription = d.controlLabel } else Modifier)
            .hoverable(source, enabled = connectable)
            .then(if (mine || connectable) Modifier.clickable {
                if (mine) model.restoreSession() else model.connectFromDetail(d, "control")
            } else Modifier),
    ) {
        DArt(Modifier.fillMaxWidth().aspectRatio(16f / 9f).graphicsLayer { scaleX = zoom; scaleY = zoom },
            portrait = d.os == "android", shot = d.shot, dim = !mine && !connectable)
        if (visible || shade > 0f) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).graphicsLayer { alpha = shade }.background(if (mine) Color(0x99060A18) else if (!connectable) Color(0x59000000) else Color(0x47000000)), contentAlignment = Alignment.Center) {
                when {
                    mine -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DIcon("cast", 40.dp, Color.White, 1.5f)
                        DTxt("已建立远程连接", color = Color.White, size = 14.sp, modifier = Modifier.padding(top = 12.dp, bottom = 12.dp))
                        Box(
                            Modifier.height(38.dp).clip(RoundedCornerShape(16.dp)).background(c.primary).padding(horizontal = 22.dp),
                            contentAlignment = Alignment.Center,
                        ) { DTxt("显示远控窗口", color = Color.White, size = 14.sp, weight = FontWeight.Medium) }
                    }
                    !connectable -> DTxt(if (d.online) "暂时无法远控" else "设备离线", color = Color.White, size = 15.sp, align = TextAlign.Center)
                    else -> Row(
                        if (d.os == "win") Modifier else Modifier.clip(RoundedCornerShape(16.dp))
                            .background(Color(0x99060A18)).padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (d.os == "android") DIcon("android", 20.dp, Color.White, 1.8f)
                        DTxt(d.controlLabel, color = Color.White, size = 17.sp, weight = FontWeight.Medium)
                        DIcon("chev-r", 18.dp, Color.White, 2f)
                    }
                }
            }
        }
    }
}

internal fun DesktopModel.connectFromDetail(device: DesktopDevice, mode: String) {
    val current = visibleDevices().singleOrNull { it.id == device.id }
    val target = controlTarget(device)
    when {
        !device.canRequestControl -> showToast(device.connectionHint(snapshot) ?: "暂时无法远控")
        current != null && !current.canRequestControl -> showToast(current.connectionHint(snapshot) ?: "暂时无法远控")
        target == null -> showToast("设备已变化，请刷新后重新选择")
        else -> perform(UiAction.ConnectDevice(target, if (mode == "view") UiSessionMode.View else UiSessionMode.Control))
    }
}

@Composable
private fun ToolButton(icon: String, label: String, modifier: Modifier, enabled: Boolean, compact: Boolean, stacked: Boolean,
    onClick: () -> Unit) {
    val c = OreachTheme.colors
    DHoverBox(
        modifier.height(50.dp),
        enabled = enabled,
        onClick = onClick,
    ) {
        val tint = if (enabled) c.onSurface else c.onSurface3
        if (stacked) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                DIcon(icon, 16.dp, tint, 1.7f)
                Spacer(Modifier.height(3.dp))
                DTxt(label, color = tint, size = 12.sp, maxLines = 1)
            }
        } else {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                DIcon(icon, if (compact) 17.dp else 19.dp, tint, 1.7f)
                Spacer(Modifier.width(if (compact) 5.dp else 8.dp))
                DTxt(label, color = tint, size = if (compact) 13.sp else 14.5.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ControlledBar(model: DesktopModel, d: DesktopDevice) {
    val c = OreachTheme.colors
    val controllers = listOfNotNull(model.session?.takeIf { model.isMineControlled(d) })
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.primary.copy(alpha = 0.11f).compositeOver(c.surface))
            .border(1.dp, c.primary.copy(alpha = 0.32f), RoundedCornerShape(16.dp)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { model.restoreSession() }
                .heightIn(min = 50.dp)
                .padding(start = 14.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DIcon("cast", 20.dp, c.primary, 1.8f)
            Spacer(Modifier.width(10.dp))
            DTxt(if (model.snapshot.mode == UiSessionMode.View) "观看中" else "远控中", color = c.primary, size = 14.sp, weight = FontWeight.SemiBold)
            Box(Modifier.padding(horizontal = 10.dp).width(1.dp).height(14.dp).background(c.primary.copy(alpha = 0.45f)))
            DTxt(
                if (model.snapshot.mode == UiSessionMode.View) "本机正在观看此设备" else "本机正在控制此设备",
                modifier = Modifier.weight(1f), color = c.primary.copy(alpha = 0.7f).compositeOver(c.onSurface), size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.surface)
                    .border(1.dp, c.divider, RoundedCornerShape(10.dp))
                    .clickable { model.endSession("已断开所有远控") }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { DTxt("断开所有远控", color = c.onSurface, size = 13.sp) }
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .clickable { model.ctlOpen = !model.ctlOpen },
                contentAlignment = Alignment.Center,
            ) {
                DIcon(if (model.ctlOpen) "chev-u" else "chev-d", 18.dp, c.primary, 2f)
            }
        }
        if (model.ctlOpen) {
            Column(Modifier.fillMaxWidth().padding(start = 44.dp, end = 14.dp, bottom = 6.dp)) {
                controllers.forEach { s ->
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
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

@OptIn(ExperimentalLayoutApi::class)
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
                .clip(RoundedCornerShape(22.dp))
                .prototypeQuickLaunchOutline(c.onSurface3)
                .clickable { model.openModal(AppsModal(d.id)) },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c.surface2), contentAlignment = Alignment.Center) {
                    DIcon("plus", 26.dp, c.onSurface, 1.8f)
                }
                DTxt("添加应用", size = 15.sp)
            }
        }
    } else {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            apps.forEach { app ->
                Column(
                    Modifier
                        .width(88.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = d.canRequestControl && !model.isMineControlled(d)) {
                            model.controlTarget(d)?.let { target ->
                                model.openModal(ConnectRouteModal(d.id, "control", model.defaultPick(d), target))
                            }
                        }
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
                    Modifier.size(56.dp).clip(CircleShape).background(c.surface2),
                    contentAlignment = Alignment.Center,
                ) { DIcon("plus", 22.dp, c.onSurface2, 1.8f) }
                DTxt("添加", modifier = Modifier.padding(top = 8.dp), size = 13.sp)
            }
        }
    }
}
