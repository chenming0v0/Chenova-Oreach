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
    val clipboard = LocalClipboardManager.current
    PhonePageColumn {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = if (shortViewport) 16.dp else 24.dp, bottom = 20.dp),
        ) {
            PText("远控伙伴设备", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(if (shortViewport) 6.dp else 10.dp))
            PText("输入伙伴设备 ID，选择来源并请求对方批准", PhoneType.bodyTight, c.onSurface2)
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
                PText("允许远控本机", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.weight(1f).semantics { heading() })
                if (home != null) {
                    Box(Modifier.guide(GuideTargetIds.ASSIST_TOGGLE)) {
                        PhoneSwitch(state.host.allow, onToggle = { host?.let { state.perform(UiAction.Listen(it.profileId, !state.host.allow)) } },
                            enabled = !state.snapshot.account.busy, label = "允许远控本机")
                    }
                }
            }
            if (home == null) {
                Spacer(Modifier.height(12.dp))
                PText(
                    when {
                        !signed -> "登录后即可在本机接收远程协助请求。"
                        state.identities().all { it.kind == SourceKind.Tailscale } -> "只登录 Tailscale 时没有设备 ID，需要官方账号或自己的服务器来分配。"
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
                    RowDivider()
                    HostRow(label = "批准方式", value = "由本机批准") {}
                }
                PText(
                    if (state.host.allow) "设备 ID 由 $home 分配，收到协助请求后在本机批准。" else "开启后才能接收新的协助请求。",
                    PhoneType.caption,
                    c.onSurface2,
                    Modifier.padding(top = 12.dp),
                )
            }
        }
        ErrorText(state.snapshot.account.notice?.message ?: host?.notice?.message ?: state.actionError)
        if (state.tsLoggedIn) PhoneCard(Modifier.padding(top = 16.dp).prototypeEnter(2)) {
            PhoneRow("允许 Tailnet 伙伴请求远控", sub = state.snapshot.tailnetApproval.address ?: "同一 Tailnet 内明确审批") {
                PhoneSwitch(state.snapshot.tailnetApproval.listening, enabled = !state.snapshot.tailnetApproval.busy, label = "允许 Tailnet 伙伴请求远控",
                    onToggle = { state.perform(UiAction.ListenTailnet(!state.snapshot.tailnetApproval.listening && !state.snapshot.tailnetApproval.stopping)) })
            }
            ErrorText(state.snapshot.tailnetApproval.notice?.message)
        }
        if (signed || state.snapshot.tailnetApproval.listening) {
            PhoneButton("查看协助请求", Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(3)
                .guide(GuideTargetIds.ASSIST_REFRESH), primary = false) { state.push(PhoneModal.Approvals()) }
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
