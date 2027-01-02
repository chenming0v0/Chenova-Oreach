// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun AccountModal(state: PhoneUiState) {
    val modal = LocalPhoneModal.current.modal
    val c = OreachTheme.colors
    val ids = state.identities()
    val shown = state.shownIdentity()
    BusinessDialog(onDismiss = { state.pop() }) {
        DialogTitle("我的账号", compact = true)
        DialogDesc("「我的」页默认按 官方服务器 > 自有服务器 > Tailscale 显示")
        DialogBody {
            DialogSection("已登录 ${ids.size}")
            Column(Modifier.guide(GuideTargetIds.ACCOUNT_ROWS)) {
            ids.forEachIndexed { index, identity ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).prototypeEnter(index, PrototypeEnter.DialogItem, identity.key)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SourceSquare(identity.kind, 22.dp)
                    Column(Modifier.weight(1f)) {
                        PText(identity.name, PhoneType.body.copy(fontWeight = FontWeight.Medium))
                        PText(
                            identity.label + (identity.extra?.let { " · $it" } ?: ""),
                            PhoneType.caption, c.onSurface2,
                        )
                    }
                    if (shown?.key == identity.key) PhoneTag("显示中", c.primary)
                }
            }
            }
            ModalStatus(state, modal)
            PhoneRow(
                title = "在「我的」页显示",
                onClick = { state.push(PhoneModal.DisplayPick()) },
                modifier = Modifier.guide(GuideTargetIds.ACCOUNT_DISPLAY),
                contentStart = 24.dp,
                contentEnd = 20.dp,
            ) {
                PText(
                    if (state.display == "auto" || ids.none { it.key == state.display }) "自动" else shown?.name.orEmpty(),
                    PhoneType.label, c.onSurface2,
                )
                ChevronRight()
            }
        }
        DialogButtons {
            PhoneButton("管理登录", Modifier.weight(1f), primary = false) {
                state.closeAll()
                state.selectTab(PhoneTab.Servers)
            }
            PhoneButton("完成", Modifier.weight(1f)) { state.pop() }
        }
        Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
            DialogLink("退出全部登录", c.poor, compact = true) {
                state.submit(modal, UiAction.LogoutAll) {
                    if (state.identities().isEmpty()) {
                        state.closeAll()
                        state.toast("已退出全部登录")
                    } else modal.error = "仍有账号未退出，请检查错误后重试"
                }
            }
        }
    }
}

@Composable
internal fun DisplayPickModal(state: PhoneUiState) {
    val modal = LocalPhoneModal.current.modal
    val c = OreachTheme.colors
    val ids = state.identities()
    val auto = ids.firstOrNull()
    BusinessDialog(onDismiss = { state.pop() }) {
        DialogTitle("「我的」页显示")
        DialogDesc("登录多个身份时，选择头部显示哪一个")
        DialogBody {
            SpinnerOption(
                selected = state.display == "auto" || ids.none { it.key == state.display },
                squareColor = c.primary,
                icon = "bolt",
                title = "自动",
                sub = "官方服务器 > 自有服务器 > Tailscale" + (auto?.let { "（现在是 ${it.name}）" } ?: ""),
                modifier = Modifier.prototypeEnter(0, PrototypeEnter.DialogItem),
                enabled = !modal.pending,
            ) { state.submit(modal, UiAction.PinIdentity(null)) }
            ids.forEachIndexed { index, identity ->
                key(identity.key) {
                    SpinnerOption(
                        selected = state.display == identity.key,
                        squareColor = sourceColor(identity.kind, c),
                        icon = identity.kind.icon,
                        title = "${identity.label} · ${identity.name}",
                        modifier = Modifier.prototypeEnter(index + 1, PrototypeEnter.DialogItem, identity.key),
                        enabled = !modal.pending,
                    ) { state.submit(modal, UiAction.PinIdentity(identity.key)) }
                }
            }
        }
        ModalStatus(state, modal)
        ErrorText(state.snapshot.preferenceError)
        DialogButtons {
            PhoneButton("确定", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
internal fun FilterPickModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    var query by remember(state) { mutableStateOf(state.deviceQuery) }
    fun applyFilter(key: String) {
        state.filter = key
        state.deviceQuery = query.trim()
        state.closeAll()
    }
    BusinessDialog(onDismiss = { state.pop() }) {
        DialogTitle("筛选设备")
        Spacer(Modifier.height(10.dp))
        DialogBody {
            PhoneTextField(query, { query = it }, "搜索设备名称、ID 或来源", Modifier.padding(horizontal = 20.dp), maxLength = 128)
            state.filters.forEach { (key, label, icon) ->
                val color = when (key) {
                    "all" -> c.primary
                    "official" -> c.srcOfficial
                    "server" -> c.srcServer
                    else -> c.srcTs
                }
                SpinnerOption(state.filter == key, color, if (key == "all") icon else "srv", label) {
                    applyFilter(key)
                }
            }
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            PhoneButton("应用", Modifier.weight(1f)) { applyFilter(state.filter) }
        }
    }
}
