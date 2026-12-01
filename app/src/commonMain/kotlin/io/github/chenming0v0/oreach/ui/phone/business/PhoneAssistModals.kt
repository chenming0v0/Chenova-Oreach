// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
    val entries = state.snapshot.library.devices.filter { if (favorites) it.favorite else it.lastConnectedAt != null }
        .sortedByDescending { it.lastConnectedAt }
    val candidate = state.snapshot.phoneAssistTarget(state.partnerId, state.assistProfileId)
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(if (favorites) "收藏设备" else "最近连接")
        DialogDesc("设备与来源账号一起保存，点击后重新查询线路。")
        DialogBody {
            if (entries.isEmpty()) Footnote(if (favorites) "还没有收藏" else "还没有连接记录", center = true)
            entries.forEachIndexed { index, device ->
                key(device.trustKey) {
                    PhoneRow(device.name, sub = "${device.id} · ${state.snapshot.phoneSourceLabel(device.profileId)}",
                        modifier = Modifier.prototypeEnter(index, PrototypeEnter.DialogItem),
                        onClick = { state.push(PhoneModal.ConnectRoute(device.trustKey, DeviceMode.Control, null)) }) {
                        if (favorites) PhoneIconButton("trash") { state.submit(modal, UiAction.ToggleFavorite(device)) }
                        else PhoneIconButton("close") { state.submit(modal, UiAction.RemoveRecent(device)) }
                    }
                }
            }
            ModalStatus(state, modal)
        }
        DialogButtons {
            if (!favorites && entries.isNotEmpty()) PhoneButton("清除最近", Modifier.weight(1f), primary = false, enabled = !modal.pending) {
                state.submit(modal, UiAction.ClearRecent)
            }
            if (favorites && candidate != null && entries.none { it.trustKey == candidate.trustKey }) {
                PhoneButton("收藏当前设备", Modifier.weight(1f), primary = false, enabled = !modal.pending) { state.submit(modal, UiAction.ToggleFavorite(candidate)) }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false, onClick = state::pop)
        }
    }
}
