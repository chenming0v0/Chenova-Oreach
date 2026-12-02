// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun AssistModal(state: PhoneUiState, modal: PhoneModal.Assist) {
    val identities = state.snapshot.orderedIdentities().filter { it.source != IdentitySource.Tailscale }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("查找伙伴设备")
        DialogDesc("选择对方设备所属的服务器账号，再查询真实线路。")
        DialogBody {
            DialogRow("设备 ID", modal.partnerId)
            identities.forEach { identity ->
                SpinnerOption(modal.profileId == identity.id,
                    sourceColor(if (identity.source == IdentitySource.Official) SourceKind.Official else SourceKind.Server, OreachTheme.colors),
                    "srv", identity.sourceName, identity.username) { modal.profileId = identity.id }
            }
            if (identities.isEmpty()) ActionOption("srv", "需要官方或自建账号", "Tailnet 设备可在我的设备中连接", "去登录") { state.push(PhoneModal.LoginPick()) }
            ActionOption("plus", "对方使用另一台服务器", "导入凭证、核对信任并登录后再选择", "添加") { state.push(PhoneModal.AddServer()) }
            ErrorText(modal.error)
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            PhoneButton("查询线路", Modifier.weight(1f), enabled = identities.any { it.id == modal.profileId }) { state.discoverAssist(modal) }
        }
    }
}

@Composable
internal fun RecentModal(state: PhoneUiState) = DeviceLibraryModal(state, favorites = false)

@Composable
internal fun FavoritesModal(state: PhoneUiState) = DeviceLibraryModal(state, favorites = true)

@Composable
private fun DeviceLibraryModal(state: PhoneUiState, favorites: Boolean) {
    val modal = LocalPhoneModal.current.modal
    val entries = if (favorites) state.snapshot.library.devices.filter { it.favorite } else state.snapshot.recentDevices()
    val catalog = state.snapshot.projectDevices().associateBy { it.key }
    val identities = state.snapshot.orderedIdentities().filter { it.source != IdentitySource.Tailscale }
    val favoritesModal = modal as? PhoneModal.Favorites
    val profileId = (favoritesModal?.profileId ?: state.assistProfileId)
        ?.takeIf { id -> identities.any { it.id == id } } ?: identities.singleOrNull()?.id
    val input = state.partnerId.trim()
    val candidate = state.snapshot.phoneAssistTarget(input, profileId)?.takeUnless { target -> entries.any { it.trustKey == target.trustKey } }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(if (favorites) "收藏设备" else "最近连接")
        if (favorites) DialogDesc("点一下把设备 ID 填进远程协助") else Spacer(Modifier.height(6.dp))
        DialogBody {
            if (entries.isEmpty()) Footnote(if (favorites) "还没有收藏" else "还没有连接记录",
                modifier = Modifier.fillMaxWidth(), center = true)
            entries.forEachIndexed { index, device ->
                key(device.trustKey) {
                    val owned = catalog[device.trustKey]
                    val subtitle = if (!favorites && owned != null) "我的设备" else device.id
                    val source = if (favorites) null else device.recentPath ?: state.snapshot.phoneSourceLabel(device.profileId)
                    val colors = OreachTheme.colors
                    val iconBg = if (favorites) Color(0xFFF5A524) else colors.surface3
                    val iconTint = if (favorites) Color.White else colors.onSurface
                    PhoneRow(device.name, sub = subtitle, subSuffix = source,
                        iconContent = {
                            Box(Modifier.size(30.dp).background(iconBg, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center) {
                                PhoneIcon(if (favorites) "star" else if (owned != null) "devices" else "assist", 17.dp, iconTint)
                            }
                        },
                        modifier = Modifier.prototypeEnter(index, PrototypeEnter.DialogItem),
                        divider = index > 0,
                        onClick = {
                            state.pop()
                            if (!favorites && owned != null) {
                                state.selectTab(PhoneTab.Devices)
                                state.openDevice(owned.key)
                            }
                            else if (device.profileId == TAILSCALE_IDENTITY) state.toast("Tailnet 设备请在我的设备中连接")
                            else if (identities.none { it.id == device.profileId }) state.toast("请先登录设备所属的账号")
                            else {
                                state.partnerId = device.id
                                state.assistProfileId = device.profileId
                            }
                        }) {
                        if (favorites) PhoneIconButton("trash", label = "取消收藏") { state.submit(modal, UiAction.ToggleFavorite(device)) }
                        else device.lastConnectedAt?.let { PText(state.snapshot.recentTime(it), PhoneType.caption, OreachTheme.colors.onSurface2) }
                    }
                }
            }
            if (favoritesModal != null && input.length >= 6) {
                if (identities.size > 1) identities.forEach { identity ->
                    SpinnerOption(profileId == identity.id,
                        sourceColor(if (identity.source == IdentitySource.Official) SourceKind.Official else SourceKind.Server, OreachTheme.colors),
                        "srv", identity.sourceName, identity.username) { favoritesModal.profileId = identity.id }
                }
                if (candidate != null) DialogRow("待收藏的设备 ID", input)
            }
            ModalStatus(state, modal)
        }
        DialogButtons {
            if (favorites && input.length >= 6 && candidate != null) {
                PhoneButton("收藏", Modifier.weight(1f), primary = false, enabled = !modal.pending) { state.submit(modal, UiAction.ToggleFavorite(candidate)) }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = favorites && candidate != null && input.length >= 6, onClick = state::pop)
        }
    }
}
