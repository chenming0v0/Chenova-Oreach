// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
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
                PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, tint = c.onSurface) { state.closeDetail() }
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
                device.name, PhoneType.pageName, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(Modifier.guide(GuideTargetIds.DEVICE_MORE)) { PhoneIconButton("more", size = 34.dp, iconSize = 22.dp) { state.push(PhoneModal.DeviceInfo(device.id)) } }
        }

        if (device.os == DeviceOs.Windows) WindowsDetail(state, device) else AndroidDetail(state, device)
    }
}

@Composable
private fun WindowsDetail(state: PhoneUiState, device: PhoneDevice) {
    val c = OreachTheme.colors
    val connect = {
        when {
            !device.online -> state.toast("设备离线，暂时连不上")
            device.noShare -> state.toast("该设备没有允许屏幕共享")
            else -> state.push(PhoneModal.ConnectRoute(device.id, DeviceMode.Control, state.defaultPick(device.id)))
        }
    }
    Column(Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Push, device.id).clip(RoundedCornerShape(22.dp)).background(c.surface)) {
        DeviceScreen(state, device, Modifier.fillMaxWidth().aspectRatio(16f / 10f), onConnect = connect)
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
                    if (!device.online) state.toast("设备离线，暂时连不上")
                    else if (action.first != DeviceMode.View) state.perform(UiAction.Unsupported(action.first.label))
                    else state.push(PhoneModal.ConnectRoute(device.id, action.first, state.defaultPick(device.id)))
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
            Modifier.fillMaxSize().drawBehind {
                drawRoundRect(
                    color = c.onSurface3,
                    cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())),
                    ),
                )
            },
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
    if (device.noShare) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(20.dp)).background(c.surface)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.padding(top = 1.dp)) { PhoneIcon("info", 22.dp, c.primary, 2f) }
            Column {
                PText("该设备没有允许屏幕共享", PhoneType.rowTitle)
                Spacer(Modifier.height(6.dp))
                PText("请在该设备的辰夕易达【设置】里打开屏幕共享权限。", PhoneType.bodyTight, c.onSurface2)
            }
        }
    }
    val connect = {
        when {
            !device.online -> state.toast("设备离线，暂时连不上")
            device.noShare -> state.toast("该设备没有允许屏幕共享")
            else -> state.push(PhoneModal.ConnectRoute(device.id, DeviceMode.Control, state.defaultPick(device.id)))
        }
    }
    Column(Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Push, device.id).clip(RoundedCornerShape(22.dp)).background(c.surface)) {
        DeviceScreen(state, device, Modifier.fillMaxWidth().height(470.dp), onConnect = connect)
        Pressable(Modifier.fillMaxWidth().guide(GuideTargetIds.DEVICE_TOOLS), scale = 0.98f, onClick = { state.push(PhoneModal.DeviceInfo(device.id)) }) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhoneIcon("info", 24.dp, c.onSurface, 1.6f)
                Spacer(Modifier.width(6.dp))
                PText("设备详情", PhoneType.labelMedium)
            }
        }
    }
}

@Composable
private fun DeviceScreen(
    state: PhoneUiState,
    device: PhoneDevice,
    modifier: Modifier,
    onConnect: () -> Unit,
) {
    val c = OreachTheme.colors
    Box(modifier.guide(GuideTargetIds.DEVICE_CONNECT).clip(RoundedCornerShape(0.dp)).clickable { onConnect() }) {
        DeviceThumb(device, Modifier.fillMaxSize(), positionY = PrototypeCrop.phoneDetail)
        if (!device.online) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.30f)))
        }
        if (!device.noShare) {
            Box(Modifier.align(Alignment.Center).size(100.dp), contentAlignment = Alignment.Center) {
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
