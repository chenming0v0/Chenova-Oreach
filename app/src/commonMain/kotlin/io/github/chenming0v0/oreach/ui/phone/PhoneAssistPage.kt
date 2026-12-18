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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import io.github.chenming0v0.oreach.domain.AssistCode
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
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
    val invite = state.invitation
    val activeCode = invite?.takeIf { it.expiresAt > state.snapshot.nowMillis / 1000 }?.code
    val allowed = state.host.allow && activeCode != null
    fun setInvitation(disable: Boolean, custom: String? = invite?.custom, customOnly: Boolean = invite?.customOnly == true) {
        val profile = host ?: return
        if (state.issuingInvitation) return
        state.issuingInvitation = true
        state.perform(UiAction.IssueAssistCode(profile.profileId, disable, custom, customOnly)) { result ->
            state.issuingInvitation = false
            if (result is UiResult.Completed && state.snapshot.hostProfile()?.accountId == profile.accountId &&
                state.snapshot.hostProfile()?.profileId == profile.profileId) {
                state.invitation = result.assistCode
                state.host.show = false
            }
        }
    }
    val clipboard = LocalClipboardManager.current
    PhonePageColumn {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PText("本设备", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.weight(1f).semantics { heading() })
                if (home != null) {
                    PText("允许他人远程协助", PhoneType.small)
                    Spacer(Modifier.width(10.dp))
                    PhoneSwitch(allowed, { setInvitation(allowed) }, enabled = !state.issuingInvitation, label = "允许他人远程协助")
                }
            }
            if (home == null) {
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
                Column(
                    Modifier.fillMaxWidth().padding(top = 16.dp).guide(GuideTargetIds.ASSIST_HOST)
                        .graphicsLayer { alpha = if (allowed) 1f else 0.4f }
                        .clip(RoundedCornerShape(16.dp)).background(c.surface2),
                ) {
                    HostRow("本设备 ID", invite?.assistId?.chunked(3)?.joinToString(" ") ?: "待生成") {
                        if (state.host.allow && activeCode != null && invite?.assistId != null) {
                            PhoneIconButton("share", label = "复制并分享") {
                                invite?.let { clipboard.setText(AnnotatedString(it.invitation())) }
                                state.toast("设备 ID 和验证码已复制")
                            }
                        }
                    }
                    if (allowed) AssistModePicker(invite, state.issuingInvitation, state.refreshPolicy) { code, only -> setInvitation(false, code, only) }
                    RowDivider(insetStart = 0.dp)
                    HostRow(
                        label = "设备验证码",
                        value = if (allowed && state.host.show) activeCode.orEmpty() else "••••••••••",
                        prominent = activeCode != null,
                    ) {
                        if (allowed) PhoneIconButton(if (state.host.show) "eye-off" else "eye", label = "显示或隐藏验证码") {
                            state.host.show = !state.host.show
                        }
                        if (allowed) PhoneIconButton("copy", size = 34.dp, iconSize = 20.dp, label = "复制设备验证码") {
                            activeCode?.let { id ->
                                clipboard.setText(AnnotatedString(id))
                                state.toast("设备验证码已复制")
                            }
                        }
                    }
                }
                if (allowed && invite?.customOnly != true) DialogLink("刷新临时验证码") { setInvitation(false) }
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

@Composable
private fun HostRow(label: String, value: String, prominent: Boolean = true, actions: @Composable () -> Unit) {
    val readableValue = value.chunked(8).joinToString("\u200B")
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PText(label, PhoneType.caption, OreachTheme.colors.onSurface2)
            Spacer(Modifier.height(3.dp))
            PText(readableValue, if (prominent) PhoneType.pageName.copy(fontSize = 22.sp, lineHeight = 28.sp,
                fontWeight = FontWeight(650), letterSpacing = 1.5.sp, fontFeatureSettings = "tnum") else PhoneType.bodyTight,
                if (prominent) OreachTheme.colors.onSurface else OreachTheme.colors.onSurface2)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
