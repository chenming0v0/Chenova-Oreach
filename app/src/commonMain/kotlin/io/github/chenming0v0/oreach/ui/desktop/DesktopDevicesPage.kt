// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.ui.integration.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceTags(model: DesktopModel, device: DesktopDevice, showCount: Boolean = false, modifier: Modifier = Modifier) {
    val c = OreachTheme.colors
    val keys = device.via.filter { model.srcOk(it) }.distinct()
    val tags: @Composable () -> Unit = {
        if (device.local) DTag("本机", c.primary)
        keys.forEach { key ->
            val (label, color) = when (key) {
                "official" -> "官方" to c.srcOfficial
                "ts" -> "TS" to c.srcTs
                else -> (model.servers.firstOrNull { "server:" + it.id == key }?.name ?: "自有") to c.srcServer
            }
            if (showCount) DeviceHeaderTag(label, color) else DTag(label, color)
        }
    }
    if (showCount) {
        FlowRow(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            DTxt("已接入 ${device.via.size} 个来源", color = c.onSurface2, size = 13.sp, maxLines = 1)
            tags()
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            tags()
        }
    }
}

@Composable
private fun DeviceHeaderTag(label: String, color: Color) {
    Box(
        Modifier.heightIn(min = 20.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        DTxt(label, color = color, size = 11.5.sp, weight = FontWeight.Medium)
    }
}

@Composable
fun AllDevicesPage(model: DesktopModel) {
    val c = OreachTheme.colors
    val devs = model.visibleDevices()
    val scroll = androidx.compose.foundation.rememberScrollState()
    LoadDevicePages(model.snapshot, model.actions, scroll, model.view == DesktopView.All)
    DPageColumn(scroll) {
        DPageTitle("全部设备", desktopStyle = true)
        if (devs.isEmpty()) {
            EmptyHero(model)
            return@DPageColumn
        }
        if (model.bannerVisible) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface)
                    .padding(start = 18.dp, end = 8.dp, top = 16.dp, bottom = 16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(Modifier.padding(top = 1.dp)) { DIcon("info", 20.dp, c.primary, 2f) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    DTxt("添加你的其他设备", size = 15.sp, weight = FontWeight.SemiBold)
                    DTxt(
                        "在另一台设备上安装辰夕易达并登录同一个账号，就能在这里远控它。",
                        modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                        color = c.onSurface2, size = 13.5.sp,
                    )
                    DSmallButton("如何添加设备") { model.openModal(HowAddModal()) }
                }
                DIconButton("close", onClick = { model.bannerVisible = false }, iconSize = 18.dp, tint = c.onSurface2, label = "关闭")
            }
        }
        val pcs = devs.filter { it.os == "win" }
        val phones = devs.filter { it.os == "android" }
        val other = devs.filter { it.os !in listOf("win", "android") }
        val firstRowId = listOf("all-pc" to pcs, "all-phone" to phones, "all-other" to other)
            .firstNotNullOfOrNull { (group, devices) -> devices.firstOrNull()?.id?.takeUnless { model.isGroupCollapsed(group) } }
        val showLocalRow = devs.none { it.local }
        DeviceGroup(model, "all-pc", "电脑 ${pcs.size + if (showLocalRow) 1 else 0}") {
            if (showLocalRow) LocalRow(model)
            pcs.forEachIndexed { index, device -> DeviceRow(model, device, index, if (device.id == firstRowId) GuideTargetIds.ALL_DEVICE_ROW else null) }
        }
        if (phones.isNotEmpty()) {
            DeviceGroup(model, "all-phone", "手机与平板 ${phones.size}") {
                phones.forEachIndexed { index, device ->
                    DeviceRow(model, device, index, if (device.id == firstRowId) GuideTargetIds.ALL_DEVICE_ROW else null)
                }
            }
        }
        if (other.isNotEmpty()) DeviceGroup(model, "all-other", "其他设备 ${other.size}") {
            other.forEachIndexed { index, device -> DeviceRow(model, device, index, if (device.id == firstRowId) GuideTargetIds.ALL_DEVICE_ROW else null) }
        }
    }
}

@Composable
private fun DeviceGroup(model: DesktopModel, key: String, label: String, content: @Composable ColumnScope.() -> Unit) {
    val c = OreachTheme.colors
    val collapsed = model.isGroupCollapsed(key)
    DHoverBox(
        Modifier.fillMaxWidth().height(36.dp),
        shape = RoundedCornerShape(8.dp),
        onClick = { model.toggleGroup(key) },
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(if (collapsed) "chev-d" else "chev-u", 16.dp, c.onSurface2, 2f)
            Spacer(Modifier.width(6.dp))
            DTxt(label, color = c.onSurface2, size = 14.5.sp, weight = FontWeight.Medium)
        }
    }
    if (!collapsed) {
        Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun LocalRow(model: DesktopModel) {
    val c = OreachTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.surface)
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsSquare("win", true, 34.dp)
        Spacer(Modifier.width(12.dp))
        DTxt(model.localName, size = 15.5.sp, weight = FontWeight.Medium)
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.clip(RoundedCornerShape(6.dp)).background(c.primary.copy(alpha = 0.16f)).padding(horizontal = 7.dp, vertical = 2.dp),
        ) { DTxt("本机", color = c.primary, size = 11.5.sp, weight = FontWeight.Medium) }
        Spacer(Modifier.weight(1f))
        DTxt(if (model.local.online) "本机运行中" else "引擎未就绪", color = if (model.local.online) c.good else c.onSurface2, size = 13.sp)
        Spacer(Modifier.width(18.dp))
    }
}

@Composable
private fun DeviceRow(model: DesktopModel, d: DesktopDevice, index: Int, guideId: String? = null) {
    val c = OreachTheme.colors
    val controlled = model.controllers(d).isNotEmpty()
    DSurfaceRow(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .prototypeEnter(index, PrototypeEnter.ListItem, d.id)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        liftOnHover = true,
        onClick = {
            model.popover = null
            model.openDevice(d.id)
        },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OsSquare(d.os, d.online, 34.dp)
            Spacer(Modifier.width(12.dp))
            DTxt(
                d.name, size = 15.5.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = c.onSurface,
            )
            Spacer(Modifier.width(8.dp))
            DeviceTags(model, d)
            Spacer(Modifier.weight(1f))
            DTxt(
                if (controlled) "被控中" else if (d.online) "在线" else (d.seen ?: "离线"),
                color = if (controlled) c.primary else if (d.online) c.good else c.onSurface2,
                size = 13.sp, maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
            DIconButton("info", onClick = { model.openModal(DeviceInfoModal(d.id)) }, iconSize = 20.dp, tint = c.onSurface, label = "设备详情")
            Spacer(Modifier.width(2.dp))
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
}

@Composable
fun OsSquare(os: String, online: Boolean, size: androidx.compose.ui.unit.Dp) {
    val c = OreachTheme.colors
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(if (size > 24.dp) 9.dp else 6.dp))
            .background(if (os == "win" && online) Color(0xFF3482FF) else c.off),
        contentAlignment = Alignment.Center,
    ) {
        DIcon(when (os) { "win" -> "win"; "android" -> "android"; else -> "devices" }, if (size > 24.dp) 18.dp else 13.dp, Color.White, 2f)
    }
}

@Composable
private fun EmptyHero(model: DesktopModel) {
    val signedIn = model.identities().isNotEmpty()
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(450.dp)
            .clip(RoundedCornerShape(26.dp)),
    ) {
            val imageWidth = maxWidth
            DArt(Modifier.fillMaxWidth().height(450.dp).prototypeSlowZoom(), portrait = false, positionY = PrototypeCrop.empty)
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(24.dp)
                    .width(380.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BoxWithConstraints(Modifier.matchParentSize()) {
                    PrototypeEmptyGlassBackground(imageWidth, 450.dp, imageWidth - 24.dp - maxWidth,
                        450.dp - 24.dp - maxHeight, Modifier.fillMaxSize())
                }
                Column(Modifier.padding(start = 19.dp, end = 19.dp, top = 21.dp, bottom = 17.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    DTxt("还没有可控设备", color = Color.White, size = 20.sp, weight = FontWeight.SemiBold, lineHeight = 27.sp)
                    DTxt(
                        "登录后，你名下的设备会出现在这里。",
                        modifier = Modifier.padding(top = 8.dp, bottom = 14.dp),
                        color = Color(0xCCFFFFFF), size = 13.5.sp, lineHeight = 22.275.sp, align = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .then(if (!signedIn) Modifier.guide(GuideTargetIds.WELCOME_LOGIN) else Modifier)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .clickable { model.openModal(LoginPickModal()) },
                        contentAlignment = Alignment.Center,
                    ) { DTxt("去登录", color = Color(0xFF0D1D55), size = 16.sp, weight = FontWeight.Medium) }
                }
            }
        }
}

@Composable
fun FavoritesPage(model: DesktopModel) {
    val c = OreachTheme.colors
    DPageColumn {
        DPageTitle("收藏设备") {
            val shape = RoundedCornerShape(12.dp)
            val interaction = remember { MutableInteractionSource() }
            DHoverBox(
                Modifier
                    .prototypePress(interaction, scale = 0.97f)
                    .height(36.dp)
                    .background(c.surface3, shape),
                shape = shape,
                onClick = { model.openModal(FavNewModal()) },
                interactionSource = interaction,
            ) {
                Row(
                    Modifier.fillMaxHeight().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DIcon("plus", 16.dp, c.onSurface, 2f)
                    DTxt("添加收藏设备", size = 14.sp, weight = FontWeight.Medium)
                }
            }
        }
        if (model.favorites.isEmpty()) {
            DTxt("还没有收藏设备", modifier = Modifier.fillMaxWidth().padding(top = 60.dp), color = c.onSurface2, size = 13.sp, align = androidx.compose.ui.text.style.TextAlign.Center)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                model.favorites.forEachIndexed { index, fav ->
                    DSurfaceRow(Modifier.fillMaxWidth().heightIn(min = 60.dp).prototypeEnter(index, PrototypeEnter.ListItem, fav.id)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFFF5A524)),
                                contentAlignment = Alignment.Center,
                            ) { DIcon("star", 17.dp, Color.White, 2f) }
                            Spacer(Modifier.width(12.dp))
                            DTxt(fav.name, modifier = Modifier.weight(1f), size = 15.5.sp, weight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            DTxt(model.savedDevice(fav.id)?.id.orEmpty(),
                                modifier = Modifier.weight(2f).padding(start = 10.dp, end = 16.dp),
                                color = c.onSurface2, size = 14.sp, align = TextAlign.End)
                            Box(
                                Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(c.primary)
                                    .clickable {
                                        model.openModal(ConnectRouteModal(fav.id, "control", null, model.savedDevice(fav.id)))
                                    }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) { DTxt("连接", color = c.onPrimary, size = 14.sp, weight = FontWeight.Medium) }
                            DIconButton("trash", onClick = { model.toggleFavorite(fav.id) }, iconSize = 18.dp,
                                tint = c.onSurface2, label = "取消收藏")
                        }
                    }
                }
            }
        }
    }
}
