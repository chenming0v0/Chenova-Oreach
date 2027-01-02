// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.*
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun PhoneDevicePage(state: PhoneUiState, device: PhoneDevice) {
    val c = OreachTheme.colors
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(Modifier.width(32.dp).height(40.dp)) {
                Box(Modifier.requiredWidth(40.dp).offset(x = (-4).dp)) {
                    PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, tint = c.onSurface, label = "返回") { state.closeDetail() }
                }
            }
            val notReady = !device.local && device.online && device.profileId != TAILSCALE_IDENTITY && !device.canRequestControl
            Box(
                Modifier.height(30.dp).clip(RoundedCornerShape(15.dp))
                    .background(
                        when {
                            !device.online -> c.surface3
                            notReady -> c.fair.copy(alpha = 0.16f)
                            else -> c.good.copy(alpha = 0.16f)
                        }
                    )
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                val status = when {
                    !device.online -> "离线"
                    !device.local && device.profileId == TAILSCALE_IDENTITY -> "组网在线"
                    notReady -> "远控未就绪"
                    else -> "在线"
                }
                val statusColor = when {
                    !device.online -> c.onSurface2
                    notReady -> c.fair
                    else -> c.good
                }
                PText(status, PhoneType.label, statusColor)
            }
            PText(
                device.name, PhoneType.pageName.copy(fontSize = 18.sp), modifier = Modifier.weight(1f).semantics { heading() },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!device.local) {
                PText("画质设置", PhoneType.label.copy(fontSize = 13.sp), modifier = Modifier
                    .clip(RoundedCornerShape(10.dp)).background(c.surface2)
                    .clickable(role = Role.Button) {
                        if (state.currentDetail()?.sameIdentity(device) == true) {
                            state.resolveDevice(device.id)?.let { state.push(PhoneModal.StreamSettings(it)) }
                        }
                    }.padding(8.dp), maxLines = 1)
            }
            Box(Modifier.guide(GuideTargetIds.DEVICE_MORE)) { PhoneIconButton("more", size = 34.dp, iconSize = 22.dp, label = "更多") { state.showDeviceInfo(device) } }
        }

        if (device.local) {
            PhoneLocalDeviceConnections(state, device)
            return@Column
        }
        val hint = when {
            device.profileId == TAILSCALE_IDENTITY && !state.snapshot.tailscale.ready -> state.snapshot.localTailnetStatus()
            device.profileId != TAILSCALE_IDENTITY && !state.snapshot.account.routeAllowed(device.profileId, state.snapshot.nowMillis / 1000) ->
                "本机账号暂不可用，请检查登录状态。"
            !device.online -> "设备离线，请检查对端网络。"
            device.assistanceUnknown -> TAILNET_PEER_READINESS
            !device.canRequestControl && device.profileId == TAILSCALE_IDENTITY -> "未确认 TS 节点身份或同一账号，请检查两端登录状态后刷新。"
            !device.canRequestControl && state.snapshot.assistanceProfiles().none { it.id == device.profileId } ->
                "本机账号登记尚未就绪，请刷新设备列表。"
            !device.canRequestControl -> "设备尚未接收远控连接，请在对端打开辰夕易达后刷新。"
            else -> null
        }
        PhoneDeviceTags(state.snapshot, device, Modifier.padding(bottom = 8.dp))
        if (device.via.size > 1) {
            val source = state.snapshot.phoneSourceLabel(device.profileId)
            PText("当前连接来源 · $source", PhoneType.caption, c.onSurface2, Modifier.padding(bottom = 8.dp))
        }
        if (hint != null) PText(hint, PhoneType.caption, c.onSurface2, Modifier.padding(bottom = 12.dp))
        when (device.os) {
            DeviceOs.Windows -> WindowsDetail(state, device)
            DeviceOs.Android -> AndroidDetail(state, device)
            DeviceOs.Unknown -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PhoneIcon("devices", 34.dp, c.onSurface2)
                PText("系统未知", PhoneType.body, c.onSurface2)
                PhoneButton(if (device.canRequestControl) "尝试连接" else "暂不可连接",
                    Modifier.fillMaxWidth().then(if (device.canRequestControl) Modifier.guide(GuideTargetIds.DEVICE_CONNECT) else Modifier),
                    enabled = device.canRequestControl) {
                    state.connectFromDetail(device, DeviceMode.Control)
                }
            }
        }
    }
}

@Composable
private fun WindowsDetail(state: PhoneUiState, device: PhoneDevice) {
    val c = OreachTheme.colors
    Column(Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Push, device.id).clip(RoundedCornerShape(22.dp)).background(c.surface)) {
        DeviceScreen(device, Modifier.fillMaxWidth().aspectRatio(16f / 10f)) { state.connectFromDetail(device, DeviceMode.Control) }
        Row(Modifier.fillMaxWidth().guide(GuideTargetIds.DEVICE_TOOLS)) {
            val actions = listOf(
                Triple(DeviceMode.Files, "folder", "文件传输"),
                Triple(DeviceMode.View, "play", "观看模式"),
                Triple(DeviceMode.Term, "terminal", "终端"),
            )
            actions.forEachIndexed { index, action ->
                DetailAction(
                    icon = action.second,
                    label = action.third,
                    enabled = device.canRequestControl,
                    drawDivider = index > 0,
                    modifier = Modifier.weight(1f),
                ) {
                    if (action.first == DeviceMode.View) state.connectFromDetail(device, action.first)
                    else state.perform(UiAction.Unsupported(action.first.label))
                }
            }
            DetailAction("grid", "更多", enabled = true, drawDivider = true, modifier = Modifier.weight(1f)) {
                state.showDeviceInfo(device)
            }
        }
    }

    PText(
        "快速启动",
        PhoneType.dialogTitle.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 28.dp, bottom = 12.dp),
    )
    Pressable(
        Modifier.fillMaxWidth().height(240.dp),
        onClick = { state.toast("当前设备暂不支持添加应用") },
    ) {
        Column(
            Modifier.fillMaxSize().prototypeQuickLaunchOutline(c.onSurface3),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.size(56.dp).clip(CircleShape).background(c.surface2), contentAlignment = Alignment.Center) {
                PhoneIcon("plus", 26.dp, c.onSurface, 1.8f)
            }
            Spacer(Modifier.height(12.dp))
            PText("添加应用", PhoneType.body, c.onSurface)
        }
    }
}

@Composable
private fun AndroidDetail(state: PhoneUiState, device: PhoneDevice) {
    val c = OreachTheme.colors
    Column(Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Push, device.id).clip(RoundedCornerShape(22.dp)).background(c.surface)) {
        DeviceScreen(device, Modifier.fillMaxWidth().height(470.dp)) { state.connectFromDetail(device, DeviceMode.Control) }
        Pressable(Modifier.fillMaxWidth(), scale = 1f, onClick = { state.showDeviceInfo(device) }) { pressed ->
            Column(
                Modifier.fillMaxWidth().background(if (pressed) c.surfacePressed else Color.Transparent).padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PhoneIcon("info", 24.dp, c.onSurface, 1.6f)
                PText("设备详情", PhoneType.label)
            }
        }
    }
}

private fun PhoneUiState.showDeviceInfo(device: PhoneDevice) {
    if (currentDetail()?.sameIdentity(device) == true) push(PhoneModal.DeviceInfo(device.id))
}

private fun PhoneUiState.connectFromDetail(device: PhoneDevice, mode: DeviceMode) {
    val current = currentDetail()?.takeIf { it.sameIdentity(device) }
    when {
        device.local || current?.local == true -> toast("这是本机，请在另一台设备上发起远程协助")
        current == null -> toast("设备列表已变化，请重新选择")
        !current.online -> toast("设备离线，暂时连不上")
        !device.canRequestControl || !current.canRequestControl -> toast("设备远控尚未就绪")
        else -> resolveDevice(device.id)?.let { perform(UiAction.ConnectDevice(it, if (mode == DeviceMode.View) UiSessionMode.View else UiSessionMode.Control)) }
    }
}

@Composable
private fun DeviceScreen(
    device: PhoneDevice,
    modifier: Modifier,
    onConnect: () -> Unit,
) {
    val c = OreachTheme.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val powerScale by animateFloatAsState(if (pressed && !LocalPrototypeMotion.current.reduced) 0.90f else 1f, label = "device-power")
    val enabled = device.canRequestControl
    val actionLabel = when { !device.online -> "设备离线"; enabled -> "连接"; else -> "远控未就绪" }
    Box(modifier.clip(RoundedCornerShape(0.dp)).semantics { contentDescription = actionLabel }
        .clickable(source, null, enabled = enabled, role = Role.Button, onClick = onConnect)) {
        DeviceThumb(device, Modifier.fillMaxSize(), positionY = PrototypeCrop.phoneDetail, dim = !enabled)
        Box(Modifier.align(Alignment.Center).size(100.dp)
            .then(if (enabled) Modifier.guide(GuideTargetIds.DEVICE_CONNECT) else Modifier)
            .graphicsLayer { scaleX = powerScale; scaleY = powerScale }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(100.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f)))
            Box(
                Modifier.size(84.dp).shadow(14.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                    .clip(CircleShape).background(Color.White.copy(alpha = if (enabled) 0.9f else 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                PhoneIcon("power", 34.dp, if (enabled) c.primary else c.off, 2.2f)
            }
        }
    }
}

@Composable
private fun DetailAction(
    icon: String,
    label: String,
    enabled: Boolean,
    drawDivider: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    Pressable(modifier, enabled = enabled, scale = 0.93f, onClick = onClick) { pressed ->
        Column(
            Modifier.fillMaxWidth()
                .background(if (pressed) c.surfacePressed else Color.Transparent)
                .drawBehind {
                    if (drawDivider) {
                        drawLine(
                            color = c.divider,
                            start = Offset(0f, 20.dp.toPx()),
                            end = Offset(0f, size.height - 20.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                }
                .padding(top = 16.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PhoneIcon(icon, 26.dp, if (enabled) c.onSurface else c.onSurface3, 1.6f)
            PText(label, PhoneType.label, if (enabled) c.onSurface else c.onSurface3)
        }
    }
}
