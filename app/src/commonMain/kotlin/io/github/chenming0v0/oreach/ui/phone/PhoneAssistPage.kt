// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun PhoneAssistPage(state: PhoneUiState) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val shortViewport = maxHeight < 370.dp
        PhoneAssistContent(state, shortViewport, sideBySide = shortViewport && maxWidth >= 500.dp)
    }
}

@Composable
private fun PhoneAssistContent(state: PhoneUiState, shortViewport: Boolean, sideBySide: Boolean) {
    val c = OreachTheme.colors
    val identities = state.identities()
    val signed = identities.isNotEmpty()
    val panel = state.assistHost?.takeIf { state.hostHome() != null }
    val listening = state.host.allow
    val account = state.snapshot.account
    val serverIds = account.storedProfileIds + identities.filter { it.kind != SourceKind.Tailscale }.map { it.key }
    val registrationPaused = serverIds.isNotEmpty() && serverIds.all { it in account.pausedProfileIds }
    PhonePageColumn {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AssistHostHeader(panel, listening, phone = true)
            }
            if (panel == null) {
                Spacer(Modifier.height(12.dp))
                PText(
                    when {
                        registrationPaused -> "本机登记已撤销。如需恢复协助，请重新登录对应的服务器。"
                        serverIds.isNotEmpty() -> "本机尚未完成登记，请刷新状态或检查服务器登录。"
                        !signed -> "登录官方或自建服务器后，可开启远程协助。"
                        else -> "仅登录 Tailscale 时，可在「我的设备」查看同账号设备。生成协助 ID 还需登录官方或自建服务器。"
                    },
                    PhoneType.small.copy(lineHeight = 22.275.sp), c.onSurface2,
                    Modifier.guide(if (serverIds.isEmpty()) GuideTargetIds.ASSIST_TS_ONLY else GuideTargetIds.ASSIST_HOST),
                )
                if (registrationPaused || serverIds.isEmpty()) {
                    DialogLink("前往服务器", compact = true) { state.selectTab(PhoneTab.Servers) }
                }
            } else {
                if (!listening && !panel.busy && panel.error == null) {
                    PText("本机暂时无法接收协助，请刷新状态。", PhoneType.small, c.onSurface2, Modifier.padding(top = 10.dp))
                }
                AssistHostBody(panel, listening, true, Modifier.padding(top = 10.dp).guide(GuideTargetIds.ASSIST_HOST), state::toast)
            }
            if (serverIds.isNotEmpty() && !registrationPaused && panel?.busy != true &&
                (panel == null || !listening || panel.error != null)) {
                HostRecoveryActions(state)
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(1, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp),
        ) {
            PText("远控伙伴设备", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(if (shortViewport) 6.dp else 10.dp))
            PText("伙伴的设备 ID", PhoneType.bodyTight.copy(lineHeight = 23.1.sp), c.onSurface2)
            Spacer(Modifier.height(8.dp))
            PhoneTextField(state.partnerId, { value -> state.partnerId = value.filter { it in '0'..'9' }.take(9) },
                "请输入设备 ID", Modifier.guide(GuideTargetIds.ASSIST_FIELD), numeric = true, background = c.surface2)
            Spacer(Modifier.height(if (shortViewport) 10.dp else 18.dp))
            if (sideBySide) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AssistStartButton(state, signed, Modifier.weight(1f))
                    AssistHistoryLinks(state, Modifier)
                }
            } else {
                AssistStartButton(state, signed, Modifier.fillMaxWidth())
                AssistHistoryLinks(state, Modifier.fillMaxWidth().padding(top = if (shortViewport) 6.dp else 16.dp))
            }
        }
    }
}

@Composable
private fun HostRecoveryActions(state: PhoneUiState) {
    var refreshing by remember(state) { mutableStateOf(false) }
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (refreshing || state.snapshot.account.busy) {
            PText("正在刷新…", PhoneType.small, OreachTheme.colors.onSurface2)
        } else {
            PhoneMiniButton("刷新状态") {
                if (!refreshing && !state.snapshot.account.busy && state.assistHost?.busy != true) {
                    refreshing = true
                    state.perform(UiAction.RefreshAccounts) { refreshing = false }
                }
            }
        }
        DialogLink("查看服务器", compact = true) { state.selectTab(PhoneTab.Servers) }
    }
}

@Composable
private fun AssistStartButton(state: PhoneUiState, signed: Boolean, modifier: Modifier) {
    if (!signed) {
        PhoneButton("登录后开始远控", modifier) { state.push(PhoneModal.LoginPick()) }
        return
    }
    if (state.snapshot.assistanceProfiles().isEmpty()) {
        PText("请先登录伙伴所在的服务器", PhoneType.caption, OreachTheme.colors.onSurface2)
        return
    }
    PhoneButton("开始远控", modifier, enabled = state.partnerId.length == 9 && state.snapshot.connection.canStart) {
        state.startAssistLookup(state.partnerId)
    }
}

@Composable
private fun AssistHistoryLinks(state: PhoneUiState, modifier: Modifier) {
    Row(
        modifier.guide(GuideTargetIds.ASSIST_RECENT),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DialogLink("最近连接") { state.push(PhoneModal.Recent()) }
        Box(Modifier.padding(horizontal = 16.dp).width(1.dp).height(16.dp)
            .background(OreachTheme.colors.onSurface3.copy(alpha = 0.5f)))
        DialogLink("收藏设备") { state.push(PhoneModal.Favorites()) }
    }
}
