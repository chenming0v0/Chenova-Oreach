// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun PhoneDevicesPage(state: PhoneUiState, enterFromDetail: Boolean = false) {
    val c = OreachTheme.colors
    val all = state.visibleDevices()
    val filterLabel = state.filters.firstOrNull { it.first == state.filter }?.second ?: "全部设备"
    val scroll = androidx.compose.foundation.rememberScrollState()
    // 其他账号的后续页也可能补全当前卡片的标签、名称和可用来源。
    LoadDevicePages(state.snapshot, state.actions, scroll, state.tab == PhoneTab.Devices && state.detailId == null)
    PhonePageColumn(scroll) {
        LargeTitle("我的设备", deviceReturnEntry(0, enterFromDetail)) {
            if (all.isNotEmpty()) {
                Box(Modifier.guide(GuideTargetIds.HOME_FILTER)) { PillButton(filterLabel, "devices", onClick = { state.push(PhoneModal.FilterPick()) }) }
            }
        }
        if (all.isEmpty()) {
            EmptyDeviceHero(state, deviceReturnEntry(1, enterFromDetail))
        } else {
            if (state.deviceQuery.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PText("搜索：${state.deviceQuery}", PhoneType.caption, c.onSurface2, Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DialogLink("清除") { state.deviceQuery = "" }
                }
            }
            val list = state.searchDevices(state.deviceQuery, all).filter(state::matchFilter).sortedByDescending { it.local }
            if (list.isEmpty()) {
                PText(
                    if (state.deviceQuery.isEmpty()) "“$filterLabel”下暂时没有设备" else "“$filterLabel”下没有匹配的设备",
                    PhoneType.caption,
                    c.onSurface2,
                    deviceReturnEntry(1, enterFromDetail).fillMaxWidth().padding(top = 40.dp),
                    textAlign = TextAlign.Center,
                )
            } else {
                val online = list.filter { it.online }
                val offline = list.filterNot { it.online }
                val onlineExpanded = state.collapsed["online"] != true
                val firstOnline = online.firstOrNull { !it.local }?.takeIf { onlineExpanded }
                val firstOffline = offline.firstOrNull { !it.local }?.takeUnless { state.collapsed["offline"] == true }
                val guideId = (firstOnline ?: firstOffline)?.id
                val offlineIndex = when {
                    online.isEmpty() -> 1
                    onlineExpanded -> 3
                    else -> 2
                }
                DeviceSection(state, "online", "在线设备", online, guideId, index = 1, enterFromDetail = enterFromDetail)
                DeviceSection(state, "offline", "离线设备", offline, guideId, index = offlineIndex, enterFromDetail = enterFromDetail)
            }
        }
        ErrorText(state.snapshot.account.notice?.message ?: state.actionError)
    }
}

@Composable
private fun deviceReturnEntry(index: Int, enterFromDetail: Boolean): Modifier {
    // 保留当前内容的入场方向，返回结束后新展开的分组走普通列表入场。
    val fromDetail = remember { enterFromDetail }
    return if (fromDetail) Modifier.prototypeEnter(index, PrototypeEnter.Back) else Modifier
}

@Composable
private fun EmptyDeviceHero(state: PhoneUiState, modifier: Modifier) {
    val signedIn = state.identities().isNotEmpty()
    BoxWithConstraints(modifier.fillMaxWidth().height(470.dp).clip(RoundedCornerShape(26.dp))) {
        val imageWidth = maxWidth
        PortraitThumb(Modifier.fillMaxSize().prototypeSlowZoom(), positionY = PrototypeCrop.empty)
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
                    "登录后，你名下的设备会出现在这里。",
                    PhoneType.small.copy(lineHeight = 22.275.sp, lineHeightStyle = phoneEmptyGlassLineHeight),
                    Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                PhoneButton(
                    "去登录",
                    Modifier.fillMaxWidth().height(46.dp).then(if (!signedIn) Modifier.guide(GuideTargetIds.WELCOME_LOGIN) else Modifier),
                    primary = false,
                    background = Color.White,
                    textColor = Color(0xFF0D1D55),
                    onClick = { state.push(PhoneModal.LoginPick()) },
                )
            }
        }
    }
}

@Composable
private fun DeviceSection(
    state: PhoneUiState,
    key: String,
    title: String,
    items: List<PhoneDevice>,
    guideId: String?,
    index: Int,
    enterFromDetail: Boolean,
) {
    if (items.isEmpty()) return
    val c = OreachTheme.colors
    val collapsed = state.collapsed[key] == true
    Pressable(
        deviceReturnEntry(index, enterFromDetail).fillMaxWidth().clip(RoundedCornerShape(10.dp)),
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
    Column(deviceReturnEntry(index + 1, enterFromDetail), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEachIndexed { cardIndex, device ->
            key(device.memberKeys) { DeviceCard(state, device, cardIndex, device.id == guideId, enterFromDetail) }
        }
    }
}

@Composable
private fun DeviceCard(state: PhoneUiState, device: PhoneDevice, index: Int, guided: Boolean, enterFromDetail: Boolean) {
    val c = OreachTheme.colors
    val controlled = device.showsSession(state.session)
    val fromDetail = remember { enterFromDetail }
    val entrance = if (fromDetail) Modifier else Modifier.prototypeEnter(index, PrototypeEnter.ListItem, device.memberKeys)
    Pressable(
        (if (guided) Modifier.guide(GuideTargetIds.HOME_DEVICE_CARD) else Modifier)
            .then(entrance).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface),
        scale = 0.93f,
        enabled = !device.local,
        onClick = { state.openDevice(device.id, expected = device) },
    ) { pressed ->
        val thumbnailScale by animateFloatAsState(
            if (pressed && !device.shot && !LocalPrototypeMotion.current.reduced) 1.06f else 1f,
            tween(800, easing = OreachMotion.out), label = "device-thumbnail-press",
        )
        // 由右侧名称和可换行的标签撑开卡片，缩略图跟随最终高度。
        Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxWidth(0.42f).fillMaxHeight().clip(RoundedCornerShape(0.dp)).background(Color(0xFF0A1230))) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    alpha = if (device.online) 1f else 0.5f
                    scaleX = thumbnailScale
                    scaleY = thumbnailScale
                }) {
                    DeviceThumb(device, Modifier.fillMaxSize())
                }
                if (device.online) {
                    DeviceOnlineBadge(device, controlled)
                }
            }
        }
        Row(
            Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.58f).heightIn(min = 96.dp)
                .padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PText(
                    device.name, PhoneType.cardTitle, if (device.online) c.onSurface else c.onSurface2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                PhoneDeviceTags(state.snapshot, device,
                    if (guided) Modifier.guide(GuideTargetIds.HOME_DEVICE_META) else Modifier, showPlatform = true)
            }
            if (!device.local) Box(Modifier.padding(start = 6.dp, end = 8.dp), contentAlignment = Alignment.Center) {
                ChevronRight(20.dp, c.onSurface3)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneDeviceTags(snapshot: UiSnapshot, device: PhoneDevice, modifier: Modifier = Modifier, showPlatform: Boolean = false) {
    val c = OreachTheme.colors
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (showPlatform) {
            val badgeColor = if (device.os == DeviceOs.Windows && device.online) c.primary else c.off
            Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(badgeColor),
                contentAlignment = Alignment.Center) {
                when (device.os) {
                    DeviceOs.Unknown -> PhoneIcon("devices", 14.dp, Color.White)
                    DeviceOs.Windows -> PhoneIcon("win", 14.dp, Color.White, 1.8f)
                    DeviceOs.Android -> AndroidMark(14.dp, Color.White, badgeColor)
                }
            }
        }
        if (device.local) PhoneTag("本机", c.primary)
        device.via.distinct().forEach { PhoneDeviceSourceTag(snapshot, it) }
    }
}

@Composable
internal fun PhoneDeviceSourceTag(snapshot: UiSnapshot, key: String, label: String? = null) {
    PhoneTag(label ?: snapshot.phoneTagLabel(key), sourceColor(phoneSourceKind(key), OreachTheme.colors))
}

@Composable
private fun DeviceOnlineBadge(device: PhoneDevice, controlled: Boolean) {
    val c = OreachTheme.colors
    var badgeSize by remember { mutableStateOf(IntSize.Zero) }
    Box(Modifier.fillMaxSize()) {
        if (badgeSize.width > 0) {
            Box(Modifier.fillMaxSize().drawWithCache {
                val inset = 8.dp.toPx()
                val mask = Path().apply {
                    addRoundRect(RoundRect(Rect(inset, inset, inset + badgeSize.width, inset + badgeSize.height), CornerRadius(11.dp.toPx())))
                }
                onDrawWithContent { clipPath(mask) { this@onDrawWithContent.drawContent() } }
            }) { DeviceThumb(device, Modifier.fillMaxSize().blur(6.dp)) }
        }
        Row(Modifier.align(Alignment.TopStart).padding(8.dp).onSizeChanged { badgeSize = it }.height(21.dp)
            .clip(RoundedCornerShape(11.dp)).background(Color.Black.copy(alpha = 0.5f)).padding(start = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val notReady = !controlled && !device.local && device.profileId != TAILSCALE_IDENTITY && !device.canRequestControl
            Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(
                when {
                    controlled -> c.primary
                    notReady -> c.fair
                    else -> Color(0xFF3EE07F)
                }
            ))
            val label = when {
                controlled -> "连接中"
                !device.local && device.profileId == TAILSCALE_IDENTITY -> "组网在线"
                !device.local && !device.canRequestControl -> "远控未就绪"
                else -> "在线"
            }
            PText(label, PhoneType.micro, Color.White, maxLines = 1)
        }
    }
}
