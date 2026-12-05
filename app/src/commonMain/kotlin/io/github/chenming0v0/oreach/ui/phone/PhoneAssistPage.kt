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
    val mainProfile = host
    val assistRoutes = mainProfile?.let { state.snapshot.assistRoutes(it.profileId) }.orEmpty()
    var selectedLine by remember(mainProfile?.profileId) { mutableStateOf(assistRoutes.firstOrNull()?.id) }
    val activeLine = assistRoutes.firstOrNull { it.id == selectedLine } ?: assistRoutes.firstOrNull()
    var helperAccount by remember(mainProfile?.profileId) { mutableStateOf("") }
    var verification by remember(mainProfile?.profileId) { mutableStateOf("") }
    var localCode by remember(mainProfile?.profileId) { mutableStateOf<AssistCode?>(null) }
    val clipboard = LocalClipboardManager.current
    PhonePageColumn {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = if (shortViewport) 16.dp else 24.dp, bottom = 20.dp),
        ) {
            PText("远控伙伴设备", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(if (shortViewport) 6.dp else 10.dp))
            PText("输入同账号设备 ID 并选择连接来源", PhoneType.bodyTight, c.onSurface2)
            Spacer(Modifier.height(if (shortViewport) 10.dp else 20.dp))
            PText("伙伴的设备 ID", PhoneType.label, c.onSurface2)
            Spacer(Modifier.height(if (shortViewport) 6.dp else 8.dp))
            PhoneTextField(
                value = state.partnerId,
                onValueChange = { state.partnerId = it },
                placeholder = "请输入设备 ID",
                modifier = Modifier.guide(GuideTargetIds.ASSIST_FIELD),
                background = c.surface2,
            )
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
                AssistHistoryLinks(state, Modifier.fillMaxWidth().padding(top = if (shortViewport) 6.dp else 12.dp))
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(1, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 20.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PText("本机连接状态", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.weight(1f).semantics { heading() })

            }
            if (home == null) {
                Spacer(Modifier.height(12.dp))
                PText(
                    when {
                        !signed -> "登录后，同账号设备可直接连接本机。"
                        state.identities().all { it.kind == SourceKind.Tailscale } -> "同账号设备可从设备列表通过 Tailscale 连接本机。"
                        else -> "本机尚未登记，请查看服务器状态。"
                    },
                    PhoneType.small, c.onSurface2, Modifier.guide(GuideTargetIds.ASSIST_TS_ONLY),
                )
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(top = 16.dp).guide(GuideTargetIds.ASSIST_HOST)
                        .graphicsLayer { alpha = if (state.host.allow) 1f else 0.4f }
                        .clip(RoundedCornerShape(16.dp)).background(c.surface2),
                ) {
                    HostRow(
                        label = "本机设备 ID",
                        value = state.host.id,
                    ) {
                        PhoneIconButton("copy", size = 34.dp, iconSize = 20.dp, label = "复制设备 ID") {
                            state.snapshot.phoneHostCopy()?.let { id ->
                                clipboard.setText(AnnotatedString(id))
                                state.toast("设备 ID 已复制")
                            }
                        }
                    }
                }
                PText(
                    if (state.host.allow) "设备 ID 由 $home 分配，同账号可直接连接。" else "正在准备本机连接。",
                    PhoneType.caption,
                    c.onSurface2,
                    Modifier.padding(top = 12.dp),
                )
            }
        }
        mainProfile?.let { profile ->
            PhoneCard(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                PText("跨账号协助", PhoneType.dialogTitle)
                PhoneTextField(helperAccount, { helperAccount = it }, placeholder = "对方账号")
                PhoneTextField(verification, { verification = it }, placeholder = "对方设备的验证码")
                activeLine?.let { line ->
                    PhoneButton("线路 · ${line.label}", Modifier.fillMaxWidth(), primary = false) { selectedLine = assistRoutes[(assistRoutes.indexOf(line) + 1) % assistRoutes.size].id }
                }
                PhoneButton("开始协助", Modifier.fillMaxWidth(), enabled = helperAccount.isNotBlank() && verification.trim().length == 10) {
                    state.perform(UiAction.ConnectAssist(profile.profileId, helperAccount, verification, activeLine?.id)) { result ->
                        if (result is UiResult.Accepted) verification = ""
                    }
                }
                PhoneButton("生成本机协助验证码", Modifier.fillMaxWidth(), primary = false) {
                    state.perform(UiAction.IssueAssistCode(profile.profileId)) { result -> localCode = (result as? UiResult.Completed)?.assistCode }
                }
                localCode?.takeIf { it.expiresAt > state.snapshot.nowMillis / 1000 }?.let { code ->
                    val username = state.snapshot.orderedIdentities().find { it.id == profile.profileId }?.username.orEmpty()
                    PText("$username  ${code.code}", PhoneType.bodyTight)
                }
            }
        }
        ErrorText(state.snapshot.account.notice?.message ?: host?.notice?.message ?: state.actionError)
        if (state.tsLoggedIn) PhoneCard(Modifier.padding(top = 16.dp).prototypeEnter(2)) {
            PText(state.snapshot.localTailnetStatus(), PhoneType.caption, c.onSurface2)
        }
    }
}

@Composable
private fun AssistStartButton(state: PhoneUiState, signed: Boolean, modifier: Modifier) {
    if (!signed) {
        PhoneButton("登录后开始远控", modifier) { state.push(PhoneModal.LoginPick()) }
        return
    }
    PhoneButton("开始远控", modifier, enabled = state.partnerId.isNotBlank()) {
        val id = state.partnerId.trim()
        val savedProfileId = state.assistProfileId
        // 旧记录的来源失效后，必须重新选择，避免同一 ID 被默认归到另一个账号。
        val needsSourceChoice = if (savedProfileId != null) {
            state.snapshot.orderedIdentities().none { it.id == savedProfileId && it.source != IdentitySource.Tailscale }
        } else {
            state.snapshot.library.devices.any { it.id == id && it.profileId == null }
        }
        if (needsSourceChoice) state.push(PhoneModal.Assist(id)) else state.startAssistLookup(id)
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
        Box(Modifier.padding(horizontal = 11.dp).width(1.dp).height(16.dp)
            .background(OreachTheme.colors.onSurface3.copy(alpha = 0.5f)))
        DialogLink("收藏设备") { state.push(PhoneModal.Favorites()) }
    }
}

@Composable
private fun HostRow(label: String, value: String, actions: @Composable () -> Unit) {
    val readableValue = value.chunked(8).joinToString("\u200B")
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PText(label, PhoneType.caption, OreachTheme.colors.onSurface2)
            Spacer(Modifier.height(3.dp))
            PText(readableValue, PhoneType.pageName.copy(fontSize = 18.sp, lineHeight = 22.sp, letterSpacing = 0.5.sp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
