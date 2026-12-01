// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun PhoneDevicesPage(state: PhoneUiState) {
    val c = OreachTheme.colors
    val all = state.visibleDevices()
    val filterLabel = state.filters.firstOrNull { it.first == state.filter }?.second ?: "全部设备"
    PhonePageColumn {
        LargeTitle("可控设备") {
            if (all.isNotEmpty()) {
                Box(Modifier.guide(GuideTargetIds.HOME_FILTER)) { PillButton(filterLabel, "devices", onClick = { state.push(PhoneModal.FilterPick()) }) }
            }
        }
        if (all.isEmpty()) {
            EmptyDeviceHero(state)
        } else {
            val list = all.filter { state.matchFilter(it) }
            if (list.isEmpty()) {
                PText(
                    "“$filterLabel”下暂时没有设备",
                    PhoneType.caption,
                    c.onSurface2,
                    Modifier.fillMaxWidth().padding(top = 40.dp),
                    textAlign = TextAlign.Center,
                )
            } else {
                DeviceSection(state, "online", "在线设备", list.filter { it.online }, list.firstOrNull { it.online && state.collapsed["online"] != true }?.id
                    ?: list.firstOrNull { !it.online && state.collapsed["offline"] != true }?.id)
                DeviceSection(state, "offline", "离线设备", list.filter { !it.online }, list.firstOrNull { it.online && state.collapsed["online"] != true }?.id
                    ?: list.firstOrNull { !it.online && state.collapsed["offline"] != true }?.id)
            }
        }
        ErrorText(state.snapshot.account.notice?.message ?: state.actionError)
        if (state.identities().isNotEmpty()) {
            if (all.isNotEmpty()) {
                PhoneButton("刷新设备", Modifier.fillMaxWidth().padding(top = 14.dp), primary = false, enabled = !state.snapshot.account.busy) {
                    state.perform(UiAction.RefreshAccounts)
                }
            }
            state.snapshot.account.profiles.forEach { profile ->
                if (state.snapshot.account.servers[profile.id]?.nextCursor != null) {
                    PhoneButton("加载更多 · ${profile.name}", Modifier.fillMaxWidth().padding(top = 8.dp), primary = false, enabled = !state.snapshot.account.busy) {
                        state.perform(UiAction.MoreDevices(profile.id))
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyDeviceHero(state: PhoneUiState) {
    val signedIn = state.identities().isNotEmpty()
    BoxWithConstraints(Modifier.fillMaxWidth().height(470.dp).clip(RoundedCornerShape(26.dp))) {
        val imageWidth = maxWidth
        PortraitThumb(Modifier.fillMaxSize(), positionY = PrototypeCrop.empty)
        Box(
            Modifier.align(Alignment.BottomCenter).padding(14.dp).fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(20.dp)),
        ) {
            BoxWithConstraints(Modifier.matchParentSize()) {
                PhoneEmptyDeviceGlass(imageWidth, 470.dp, 14.dp,
                    470.dp - 14.dp - maxHeight, Modifier.fillMaxSize())
            }
            Column(
                Modifier.fillMaxWidth().padding(start = 19.dp, end = 19.dp, top = 21.dp, bottom = 17.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PText("还没有可控设备", PhoneType.dialogTitle.copy(fontSize = 20.sp, lineHeight = 27.sp,
                    lineHeightStyle = phoneEmptyGlassLineHeight), Color.White, maxLines = 1)
                Spacer(Modifier.height(8.dp))
                PText(
                    if (signedIn) "设备列表暂时为空，可刷新或检查其他设备的登录状态。" else "登录后，你名下的设备会出现在这里。",
                    PhoneType.small.copy(lineHeight = 22.275.sp, lineHeightStyle = phoneEmptyGlassLineHeight),
                    Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                PhoneButton(
                    if (signedIn) "刷新设备" else "去登录",
                    Modifier.fillMaxWidth().height(46.dp).guide(GuideTargetIds.WELCOME_LOGIN),
                    primary = false,
                    enabled = !signedIn || !state.snapshot.account.busy,
                    background = Color.White,
                    textColor = Color(0xFF0D1D55),
                    onClick = {
                        if (signedIn) state.perform(UiAction.RefreshAccounts)
                        else state.push(PhoneModal.LoginPick())
                    },
                )
            }
        }
    }
}

@Composable
private fun DeviceSection(state: PhoneUiState, key: String, title: String, items: List<PhoneDevice>, guideId: String?) {
    if (items.isEmpty()) return
    val c = OreachTheme.colors
    val collapsed = state.collapsed[key] == true
    Pressable(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
        scale = 1f,
        onClick = { state.collapsed[key] = !collapsed },
    ) { pressed ->
        Row(
            Modifier.fillMaxWidth()
                .background(if (pressed) c.surfacePressed.copy(alpha = 0.35f) else Color.Transparent)
                .padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PText("$title ${items.size}", PhoneType.body, c.onSurface2)
            Box(Modifier.size(16.dp).graphicsLayer { rotationZ = if (collapsed) 180f else 0f }) {
                PhoneIcon("chev-u", 16.dp, c.onSurface2, 2f)
            }
        }
    }
    if (collapsed) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEachIndexed { index, device ->
            key(device.id) { DeviceCard(state, device, index, device.id == guideId) }
        }
    }
}

@Composable
private fun DeviceCard(state: PhoneUiState, device: PhoneDevice, index: Int, guided: Boolean) {
    val c = OreachTheme.colors
    val controlled = state.session?.deviceId == device.id
    Pressable(
        (if (guided) Modifier.guide(GuideTargetIds.HOME_DEVICE_CARD) else Modifier).prototypeEnter(index, PrototypeEnter.ListItem, device.id).fillMaxWidth().height(96.dp).clip(RoundedCornerShape(20.dp)).background(c.surface),
        scale = 0.965f,
        onClick = { state.openDevice(device.id) },
    ) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().weight(0.42f).background(Color(0xFF0A1230))) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (device.online) 1f else 0.5f }) {
                    DeviceThumb(device, Modifier.fillMaxSize())
                }
                if (device.online) {
                    Row(
                        Modifier.align(Alignment.TopStart).padding(8.dp).height(21.dp)
                            .clip(RoundedCornerShape(11.dp)).background(Color.Black.copy(alpha = 0.5f))
                            .padding(start = 6.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(if (controlled) c.primary else Color(0xFF3EE07F)))
                        PText(if (controlled) "连接中" else "在线", PhoneType.micro, Color.White, maxLines = 1)
                    }
                }
            }
            Row(
                Modifier.fillMaxSize().weight(0.58f).padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    PText(
                        device.name, PhoneType.cardTitle, if (device.online) c.onSurface else c.onSurface2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Row(if (guided) Modifier.guide(GuideTargetIds.HOME_DEVICE_META) else Modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val badgeColor = if (device.platform == "windows" && device.online) c.primary else c.off
                        Box(
                            Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(badgeColor),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (device.platform == "unknown") {
                                PhoneIcon("devices", 14.dp, Color.White)
                            } else if (device.platform == "windows") {
                                PhoneIcon("win", 14.dp, Color.White, 1.8f)
                            } else {
                                AndroidMark(14.dp, Color.White, badgeColor)
                            }
                        }
                        val tags = device.via.filter { state.srcOk(it) }
                            .map { key -> if (key.startsWith("server:")) SourceKind.Server else if (key == "ts") SourceKind.Tailscale else SourceKind.Official }
                            .distinct()
                        tags.forEach { kind ->
                            PhoneTag(
                                kind.short,
                                sourceColor(kind, c),
                            )
                        }
                    }
                }
                Box(Modifier.padding(start = 6.dp, end = 8.dp), contentAlignment = Alignment.Center) {
                    ChevronRight(20.dp, c.onSurface3)
                }
            }
        }
    }
}

