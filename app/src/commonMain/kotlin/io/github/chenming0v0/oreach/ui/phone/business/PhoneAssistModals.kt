// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun AssistModal(state: PhoneUiState, modal: PhoneModal.Assist) {
    val profile = modal.profileId
    val verified = modal.stage == "route"
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle(when {
            profile == null -> "选择伙伴所在的服务器"
            verified -> "远程控制 · 选择线路"
            else -> "输入设备验证码"
        })
        DialogDesc("设备 ID · ${modal.partnerId.chunked(3).joinToString(" ")}")
        if (profile == null) {
            DialogBody {
                state.snapshot.assistanceProfiles().forEach { identity ->
                    DialogLink(state.snapshot.assistSourceLabel(identity)) {
                        val source = state.snapshot.resolveAssistSource(modal.partnerId, identity.id)
                        modal.error = source.error
                        state.bindAssist(modal, source.owner)
                    }
                }
                ErrorText(modal.error)
            }
        } else if (verified) {
            val routes = state.snapshot.assistRoutes(profile)
            val selected = routes.firstOrNull { it.key == (modal.pick ?: "direct") }
            DialogBody {
                routes.forEachIndexed { index, route ->
                    val source = when {
                        route.id == "tailscale" -> SourceKind.Tailscale
                        route.id == null && state.snapshot.sourceKey(profile) == "official" -> SourceKind.Official
                        else -> SourceKind.Server
                    }
                    val line = PhoneLine(route.key, route.label, route.description, null, source, route.key, true, latencyLabel = "")
                    LineOption(state, line, route == selected, modifier = Modifier.prototypeEnter(index, PrototypeEnter.DialogItem)) {
                        modal.pick = route.key
                    }
                }
            }
            PhoneRouteButtons(selected != null && !modal.pending && state.snapshot.connection.canStart, state::pop) {
                if (selected != null && state.top() === modal && !modal.closing) {
                    val action = UiAction.Assist(profile, modal.partnerId, modal.code, selected.id, owner = modal.owner)
                    state.pop()
                    state.perform(action)
                }
            }
        } else {
            DialogBody {
                PhoneTextField(modal.code, { if (!modal.pending) modal.code = it.trim().take(16) },
                    "请输入设备验证码", password = true)
                ErrorText(modal.error)
            }
            DialogButtons {
                PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
                PhoneButton("验证", Modifier.weight(1f), enabled = !modal.pending && io.github.chenming0v0.oreach.domain.validAssistCode(modal.code)) {
                    state.submit(modal, UiAction.Assist(profile, modal.partnerId, modal.code, verifyOnly = true, owner = modal.owner)) {
                        modal.stage = "route"
                    }
                }
            }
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
    val entries = if (favorites) state.snapshot.partnerFavorites() else state.snapshot.recentDevices()
    val favoritesById = if (favorites) entries.groupBy(SavedDevice::id) else emptyMap()
    val catalog = state.snapshot.projectDevices().associateBy { it.key }
    val identities = state.snapshot.orderedIdentities().filter { it.source != IdentitySource.Tailscale }
    val favoritesModal = modal as? PhoneModal.Favorites
    var editingFavorite by remember(modal) { mutableStateOf(false) }
    var showSourcePicker by remember(modal) { mutableStateOf(false) }
    var selectedFavorite by remember(modal) { mutableStateOf<SavedDevice?>(null) }
    var note by remember(modal) { mutableStateOf("") }
    var code by remember(modal) { mutableStateOf("") }
    val editing = selectedFavorite
    val input = state.partnerId.trim()
    val currentProfileId = favoritesModal?.profileId ?: state.snapshot.resolveAssistSource(input).owner?.profile
    val favoriteSources = if (favoritesModal != null && input.matches(Regex("[0-9]{9}")) && !state.snapshot.isOwnedDevice(SavedDevice(input, ""))) {
        identities.filter { identity -> entries.none { it.profileId == identity.id && it.id == input } }
    } else emptyList()
    val singleSource = favoriteSources.singleOrNull()?.takeIf {
        identities.size == 1 && (currentProfileId == null || it.id == currentProfileId)
    }
    val selectedSource = singleSource ?: favoriteSources.firstOrNull { it.id == currentProfileId }
    val candidate = selectedSource?.let { state.snapshot.phoneAssistTarget(input, it.id)?.copy(name = "伙伴设备") }
    val pickingSource = showSourcePicker || selectedSource == null

    fun resetFavoriteDraft() {
        editingFavorite = false
        showSourcePicker = false
        favoritesModal?.profileId = null
        modal.error = null
    }

    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(if (favorites) "收藏设备" else "最近连接")
        if (favorites && !editingFavorite) DialogDesc("选择已收藏的设备")
        else Spacer(Modifier.height(6.dp))
        if (editing != null) DialogBody {
            DialogRow("设备 ID", editing.id)
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PhoneTextField(note, { note = it }, "备注名称（可选）")
                PhoneTextField(code, { code = it.trim().take(16) }, "设备验证码（可选）", password = true)
            }
            ModalStatus(state, modal)
        } else if (editingFavorite && favoritesModal != null) DialogBody {
            when {
                favoriteSources.isEmpty() -> Footnote("当前没有可收藏的账号", Modifier.fillMaxWidth(), center = true)
                pickingSource -> {
                    DialogSection("选择收藏账号")
                    favoriteSources.forEach { identity ->
                        SpinnerOption(identity.id == selectedSource?.id,
                            sourceColor(if (identity.source == IdentitySource.Official) SourceKind.Official else SourceKind.Server, OreachTheme.colors),
                            "srv", identity.sourceName, identity.username, enabled = !modal.pending) {
                            favoritesModal.profileId = identity.id
                            showSourcePicker = false
                        }
                    }
                }
                selectedSource != null -> Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PText("收藏到：${selectedSource.sourceName} · ${selectedSource.username}",
                        PhoneType.small, OreachTheme.colors.onSurface2, Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (favoriteSources.size > 1) {
                        Pressable(
                            Modifier.height(40.dp).semantics { role = Role.Button },
                            enabled = !modal.pending,
                            onClick = { showSourcePicker = true },
                        ) {
                            Box(Modifier.fillMaxHeight().padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                                PText("切换账号", PhoneType.small, OreachTheme.colors.primary)
                            }
                        }
                    }
                }
            }
            ModalStatus(state, modal)
        } else DialogBody {
            if (entries.isEmpty()) Footnote(if (favorites) "还没有收藏" else "还没有连接记录",
                modifier = Modifier.fillMaxWidth(), center = true)
            entries.forEachIndexed { index, device ->
                key(device.trustKey) {
                    val owned = catalog[device.trustKey]
                    val subtitle = if (favorites) null else device.id
                    val source = if (favorites) state.favoriteSourceLabel(device, favoritesById[device.id].orEmpty())
                    else device.recentPath ?: state.snapshot.phoneSourceLabel(device.profileId)
                    val colors = OreachTheme.colors
                    val iconBg = if (favorites) Color(0xFFF5A524) else colors.surface3
                    val iconTint = if (favorites) Color.White else colors.onSurface
                    PhoneRow(device.name, sub = subtitle, subSuffix = source,
                        iconContent = {
                            Box(Modifier.size(30.dp).background(iconBg, RoundedCornerShape(9.dp)),
                                contentAlignment = Alignment.Center) {
                                PhoneIcon(if (favorites) "star" else if (owned != null) "devices" else "assist", if (favorites) 17.dp else 18.dp, iconTint, if (favorites) 2f else 1.8f)
                            }
                        },
                        modifier = Modifier.prototypeEnter(index, PrototypeEnter.DialogItem),
                        divider = index > 0,
                        onClick = {
                            state.finishDismiss(modal)
                            when {
                                owned != null -> {
                                    state.selectTab(PhoneTab.Devices)
                                    state.openDevice(owned.key)
                                }
                                device.profileId == TAILSCALE_IDENTITY -> state.toast("Tailnet 设备请在我的设备中连接")
                                else -> {
                                    state.startAssistLookup(device.id, device.profileId)
                                }
                            }
                        }) {
                        if (favorites) {
                            FavoriteMenu(device.trustKey, edit = {
                                selectedFavorite = device
                                note = device.name
                                code = state.favoriteCodes.read(device)
                            }, remove = { state.submit(modal, UiAction.ToggleFavorite(device)) })
                        }
                        else device.lastConnectedAt?.let { PText(state.snapshot.recentTime(it), PhoneType.label, OreachTheme.colors.onSurface2) }
                    }
                }
            }
            ModalStatus(state, modal)
        }
        if (editingFavorite) {
            val summary = if (input.length > 16) "${input.take(8)}…${input.takeLast(6)}" else input
            PText("设备 ID · $summary", PhoneType.caption, OreachTheme.colors.onSurface2,
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DialogButtons {
            if (editing != null) {
                PhoneButton("保存修改", Modifier.weight(1f), enabled = !modal.pending) {
                    val saved = editing.copy(name = note.trim().ifEmpty { "伙伴设备" })
                    state.submit(modal, UiAction.ToggleFavorite(saved, save = true)) {
                        state.favoriteCodes.save(saved, code)
                        code = ""
                        selectedFavorite = null
                    }
                }
            } else if (editingFavorite) {
                PhoneButton("取消新增", Modifier.weight(1f), primary = false, enabled = !modal.pending, onClick = ::resetFavoriteDraft)
                if (!pickingSource && candidate != null) {
                    PhoneButton("收藏", Modifier.weight(1f), enabled = !modal.pending) {
                        state.submit(modal, UiAction.ToggleFavorite(candidate), completed = ::resetFavoriteDraft)
                    }
                }
            } else if (favoriteSources.isNotEmpty()) {
                val otherAccount = selectedSource == null && currentProfileId != null
                PhoneButton(if (otherAccount) "收藏到其他账号" else "收藏当前设备",
                    Modifier.weight(1f), primary = false, enabled = !modal.pending) {
                    if (singleSource != null && candidate != null) state.submit(modal, UiAction.ToggleFavorite(candidate))
                    else {
                        modal.error = null
                        editingFavorite = true
                    }
                }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = !editingFavorite && favoriteSources.isNotEmpty(), onClick = state::pop)
        }
    }
}

private fun PhoneUiState.favoriteSourceLabel(device: SavedDevice, sameId: List<SavedDevice>): String? {
    if (sameId.size < 2) return null
    val label = snapshot.phoneSourceLabel(device.profileId)
    val sameName = sameId.any { it.profileId != device.profileId && snapshot.phoneSourceLabel(it.profileId) == label }
    if (device.profileId == TAILSCALE_IDENTITY || !sameName) return label
    return snapshot.account.profiles.firstOrNull { it.id == device.profileId }?.let { hostOf(it.url) }
        ?: device.profileId?.let { "来源账号不可用（$it）" }
        ?: "未记录来源"
}
