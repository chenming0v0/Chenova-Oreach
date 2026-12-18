// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun ProfileChoice(model: DesktopModel, selected: String?, includeTailnet: Boolean = true, onSelect: (String) -> Unit) {
    DialogDesc("选择设备所在的账号", 4.dp)
    val identities = model.snapshot.orderedIdentities().filter { includeTailnet || it.source != IdentitySource.Tailscale }
    identities.forEach { identity ->
        Row(Modifier.fillMaxWidth().clickable { onSelect(identity.id) }.padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DCheck(selected == identity.id)
            DTxt("${identity.sourceName} · ${identity.username}", size = 14.sp)
        }
    }
    if (identities.isEmpty()) BtnRow {
        DPrimaryButton("登录", Modifier.weight(1f)) { model.openModal(LoginPickModal()) }
    }
}

@Composable
internal fun FavNewContent(model: DesktopModel, m: FavNewModal) {
    DialogTitle(if (m.editing) "编辑收藏设备" else "添加收藏设备")
    Spacer(Modifier.height(12.dp))
    if (m.editing) DialogRow("设备 ID", m.id, mono = true)
    else DialogField("设备 ID", m.id, { raw -> m.id = raw.filter { it in '0'..'9' }.take(9) }, "请输入九位设备 ID")
    DialogField("设备验证码（可选）", m.code, { m.code = it.trim().take(16) }, password = true)
    DialogField("备注名称（可选）", m.name, { m.name = it }, "请输入名称")
    if (!m.editing) ProfileChoice(model, m.profileId, includeTailnet = false) { m.profileId = it }
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton(if (m.editing) "保存修改" else "添加", Modifier.weight(1f), enabled = !m.busy) {
            val id = m.id.trim()
            val profile = m.profileId
            if (!id.matches(Regex("[0-9]{9}")) || model.snapshot.assistanceProfiles().none { it.id == profile }) m.error = "请填写设备 ID 并选择已登录账号"
            else {
                val device = SavedDevice(id, m.name.trim().ifEmpty { "伙伴设备" }, profile)
                if (!m.editing && model.snapshot.library.devices.any { it.trustKey == device.trustKey && it.favorite }) m.error = "这台设备已收藏"
                else {
                    val code = m.code
                    model.submit(m, UiAction.ToggleFavorite(device, save = true)) {
                        model.favoriteCodes.save(device, code)
                        model.dismiss(m)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FavoriteActions(model: DesktopModel, device: SavedDevice) {
    var expanded by remember(device.trustKey) { mutableStateOf(false) }
    if (expanded) {
        DSmallButton("编辑") {
            expanded = false
            model.openModal(FavNewModal(device.id, model.favoriteCodes.read(device), device.name, editing = true).apply {
                profileId = device.profileId
            })
        }
        DSmallButton("删除设备") { model.toggleFavorite(device.trustKey) }
    }
    DIconButton("more", onClick = { expanded = !expanded }, iconSize = 18.dp, label = "更多操作")
}

@Composable
internal fun FavoritesContent(model: DesktopModel) {
    DialogTitle("收藏设备")
    DialogDesc("按收藏时选择的账号连接")
    model.favorites.forEach { favorite ->
        val device = model.snapshot.savedDevice(favorite.id) ?: return@forEach
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f).clickable { model.assistProfileId = device.profileId; openAssist(model, device.id) }) {
                DTxt(favorite.name, size = 16.sp)
            }
            FavoriteActions(model, device)
        }
    }
    if (model.favorites.isEmpty()) DialogDesc("还没有收藏设备")
    BtnRow {
        DSecondaryButton("添加", Modifier.weight(1f)) { model.openModal(FavNewModal()) }
        DPrimaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
internal fun RecentContent(model: DesktopModel) {
    DialogTitle("最近连接")
    if (model.recent.isEmpty()) DialogDesc("还没有连接记录")
    model.recent.forEach { recent ->
        val key = recent.deviceId ?: return@forEach
        val device = model.savedDevice(key)
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { model.openDevice(key) }) {
                DTxt(recent.name, size = 16.sp)
                DTxt(recent.path, color = OreachTheme.colors.onSurface2, size = 13.sp)
            }
            DTxt(recent.whenText, color = OreachTheme.colors.onSurface2, size = 13.sp)
            if (device != null) DIconButton("close", onClick = { model.perform(UiAction.RemoveRecent(device)) }, iconSize = 18.dp)
        }
    }
    BtnRow {
        if (model.recent.isNotEmpty()) DSecondaryButton("清除最近", Modifier.weight(1f)) { model.perform(UiAction.ClearRecent) }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}
