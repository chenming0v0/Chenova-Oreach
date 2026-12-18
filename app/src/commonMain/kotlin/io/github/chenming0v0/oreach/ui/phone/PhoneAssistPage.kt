// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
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
    val signed = state.identities().isNotEmpty()
    val home = state.hostHome()
    val host = state.snapshot.hostProfile()
    val profiles = state.snapshot.assistanceProfiles()
    val source = profiles.firstOrNull { it.id == state.assistProfileId } ?: profiles.firstOrNull()
    val panel = state.assistHost
    val allowed = state.host.allow && panel?.invitation != null
    PhonePageColumn {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AssistHostHeader(panel, allowed, phone = true)
            }
            if (home == null || panel == null) {
                Spacer(Modifier.height(12.dp))
                PText(
                    when {
                        !signed -> "登录后，同账号设备可直接连接本机。"
                        state.identities().all { it.kind == SourceKind.Tailscale } -> "同账号设备可从设备列表通过 Tailscale 连接本机。"
                        else -> "本机尚未登记，请查看服务器状态。"
                    },
                    PhoneType.small.copy(lineHeight = 22.275.sp), c.onSurface2, Modifier.guide(GuideTargetIds.ASSIST_TS_ONLY),
                )
            } else {
                AssistHostBody(panel, allowed, true, Modifier.padding(top = 10.dp).guide(GuideTargetIds.ASSIST_HOST), state::toast)
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(1, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp),
        ) {
            PText("远控伙伴设备", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(if (shortViewport) 6.dp else 10.dp))
            PText("伙伴的设备 ID", PhoneType.bodyTight.copy(lineHeight = 23.1.sp), c.onSurface2)
            Spacer(Modifier.height(if (shortViewport) 10.dp else 20.dp))
            if (profiles.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                profiles.forEach { identity -> DialogLink(if (identity.id == source?.id) "✓ ${identity.sourceName}" else identity.sourceName) { state.assistProfileId = identity.id } }
            }
            PhoneTextField(state.partnerId, { value -> state.partnerId = value.filter { it in '0'..'9' }.take(9) },
                "伙伴的九位设备 ID", Modifier.guide(GuideTargetIds.ASSIST_FIELD), numeric = true, background = c.surface2)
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

        ErrorText(state.snapshot.connection.notice?.message ?: state.snapshot.account.notice?.message ?: host?.notice?.message ?: state.actionError)
        if (state.tsLoggedIn) PhoneCard(Modifier.padding(top = 16.dp).prototypeEnter(2)) {
            PText(state.snapshot.localTailnetStatus(), PhoneType.caption.copy(lineHeight = 20.sp), c.onSurface2,
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
        }
    }
}

@Composable
private fun AssistStartButton(state: PhoneUiState, signed: Boolean, modifier: Modifier) {
    if (!signed) {
        PhoneButton("登录后开始远控", modifier) { state.push(PhoneModal.LoginPick()) }
        return
    }
    val profiles = state.snapshot.assistanceProfiles()
    val source = profiles.firstOrNull { it.id == state.assistProfileId } ?: profiles.firstOrNull()
    if (source == null) {
        PText("请先登录伙伴所在的服务器", PhoneType.caption, OreachTheme.colors.onSurface2)
        return
    }
    PhoneButton("开始远控", modifier, enabled = state.partnerId.length == 9 && state.snapshot.connection.canStart) {
        state.assistProfileId = source.id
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
