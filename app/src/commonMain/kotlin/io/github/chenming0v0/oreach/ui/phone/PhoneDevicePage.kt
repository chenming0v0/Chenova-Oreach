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
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.offset(x = (-8).dp)) {
                PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, tint = c.onSurface, label = "返回") { state.closeDetail() }
            }
            Box(
                Modifier.height(30.dp).clip(RoundedCornerShape(15.dp))
                    .background(if (device.online) c.good.copy(alpha = 0.16f) else c.surface3)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                PText(if (device.online) "在线" else "离线", PhoneType.label, if (device.online) c.good else c.onSurface2)
            }
            PText(
                device.name, PhoneType.pageName, modifier = Modifier.weight(1f).semantics { heading() },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(Modifier.guide(GuideTargetIds.DEVICE_MORE)) { PhoneIconButton("more", size = 34.dp, iconSize = 22.dp, label = "更多") { state.push(PhoneModal.DeviceInfo(device.id)) } }
        }

        if (device.local) {
            PhoneLocalDeviceConnections(state, device)
            return@Column
        }
        if (device.assistanceUnknown) PText(TAILNET_PEER_READINESS, PhoneType.caption, c.onSurface2,
            Modifier.padding(bottom = 12.dp))
        if (device.noShare && (!device.online || device.os != DeviceOs.Windows)) {
            DeviceAssistanceNotice(device.online)
        }
        if (device.os == DeviceOs.Windows) WindowsDetail(state, device) else AndroidDetail(state, device)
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
                    enabled = device.online,
                    drawDivider = index > 0,
                    modifier = Modifier.weight(1f),
                ) {
                    if (action.first == DeviceMode.View) state.connectFromDetail(device, action.first)
                    else state.perform(UiAction.Unsupported(action.first.label))
                }
            }
            DetailAction("grid", "更多", enabled = true, drawDivider = true, modifier = Modifier.weight(1f)) {
                state.push(PhoneModal.DeviceInfo(device.id))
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
        onClick = { state.toast("「添加应用」在原型里没有展开") },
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
private fun DeviceAssistanceNotice(online: Boolean) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(20.dp)).background(c.surface)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(top = 1.dp)) { PhoneIcon("info", 22.dp, c.primary, 2f) }
        Column {
            PText(if (online) "该设备当前不接收远程协助" else "目录记录为不接收远程协助", PhoneType.rowTitle)
            Spacer(Modifier.height(6.dp))
            PText(
                if (online) "请在该设备的「远程协助」页开启「允许远控本机」。" else "设备离线，待重新上线后可查看远程协助状态。",
                PhoneType.bodyTight, c.onSurface2,
            )
        }
    }
}

@Composable
private fun AndroidDetail(state: PhoneUiState, device: PhoneDevice) {
    val c = OreachTheme.colors
    Column(Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Push, device.id).clip(RoundedCornerShape(22.dp)).background(c.surface)) {
        DeviceScreen(device, Modifier.fillMaxWidth().height(470.dp)) { state.connectFromDetail(device, DeviceMode.Control) }
        Pressable(Modifier.fillMaxWidth(), scale = 0.98f, onClick = { state.push(PhoneModal.DeviceInfo(device.id)) }) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PhoneIcon("info", 24.dp, c.onSurface, 1.6f)
                PText("设备详情", PhoneType.labelMedium)
            }
        }
    }
}

private fun PhoneUiState.connectFromDetail(device: PhoneDevice, mode: DeviceMode) {
    when {
        device.local -> toast("这是本机，请在另一台设备上发起远程协助")
        !device.online -> toast("设备离线，暂时连不上")
        device.noShare -> toast("该设备当前不接收远程协助请求")
        else -> push(PhoneModal.ConnectRoute(device.id, mode, defaultPick(device.id)))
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
    val actionLabel = when {
        !device.online -> "设备离线"
        device.noShare -> "该设备当前不接收远程协助请求"
        else -> "连接"
    }
    Box(modifier.clip(RoundedCornerShape(0.dp)).semantics { contentDescription = actionLabel }
        .clickable(source, null, role = Role.Button, onClick = onConnect)) {
        DeviceThumb(device, Modifier.fillMaxSize(), positionY = PrototypeCrop.phoneDetail, dim = !device.online)
        if (!device.noShare) {
            Box(Modifier.align(Alignment.Center).size(100.dp)
                .then(if (device.online) Modifier.guide(GuideTargetIds.DEVICE_CONNECT) else Modifier)
                .graphicsLayer { scaleX = powerScale; scaleY = powerScale }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(100.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f)))
                Box(
                    Modifier.size(84.dp).shadow(14.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(CircleShape).background(Color.White.copy(alpha = if (device.online) 0.9f else 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    PhoneIcon("power", 34.dp, if (device.online) c.primary else c.off, 2.2f)
                }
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
    Pressable(modifier, enabled = enabled, scale = 0.96f, onClick = onClick) {
        Column(
            Modifier.fillMaxWidth()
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
