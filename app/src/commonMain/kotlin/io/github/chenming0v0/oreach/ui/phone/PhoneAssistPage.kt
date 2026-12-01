// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun PhoneAssistPage(state: PhoneUiState) {
    val c = OreachTheme.colors
    val signed = state.identities().isNotEmpty()
    val ready = state.partnerId.isNotBlank()
    val home = state.hostHome()
    val host = state.snapshot.hostProfile()
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
    ) {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 20.dp),
        ) {
            PText("远控伙伴设备", PhoneType.dialogTitle.copy(fontSize = 19.sp))
            Spacer(Modifier.height(10.dp))
            PText("输入伙伴设备 ID，选择来源并请求对方批准", PhoneType.bodyTight, c.onSurface2)
            Spacer(Modifier.height(20.dp))
            PText("伙伴的设备 ID", PhoneType.label, c.onSurface2)
            Spacer(Modifier.height(8.dp))
            PhoneTextField(
                value = state.partnerId,
                onValueChange = { state.partnerId = it },
                placeholder = "请输入设备 ID",
                modifier = Modifier.guide(GuideTargetIds.ASSIST_FIELD),
                background = c.surface2,
            )
            Spacer(Modifier.height(18.dp))
            if (signed) {
                PhoneButton("开始远控", Modifier.fillMaxWidth(), enabled = ready) {
                    state.startAssistLookup(state.partnerId)
                }
            } else {
                PhoneButton("登录后开始远控", Modifier.fillMaxWidth()) {
                    state.push(PhoneModal.LoginPick())
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp).guide(GuideTargetIds.ASSIST_RECENT),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogLink("最近连接") { state.push(PhoneModal.Recent()) }
                Box(Modifier.padding(horizontal = 11.dp).width(1.dp).height(16.dp).background(c.onSurface3.copy(alpha = 0.5f)))
                DialogLink("收藏设备") { state.push(PhoneModal.Favorites()) }
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(1, PrototypeEnter.Page, state.tab).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 20.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PText("允许远控本机", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.weight(1f))
                if (home != null) {
                    Box(Modifier.guide(GuideTargetIds.ASSIST_TOGGLE)) {
                        PhoneSwitch(state.host.allow, onToggle = { host?.let { state.perform(UiAction.Listen(it.profileId, !state.host.allow)) } }, enabled = !state.snapshot.account.busy)
                    }
                }
            }
            if (home == null) {
                Spacer(Modifier.height(12.dp))
                PText(
                    if (state.tsLoggedIn && state.identities().all { it.kind == SourceKind.Tailscale }) "只登录 Tailscale 时没有控制面设备 ID，可在我的设备中连接伙伴。"
                    else "登录并注册本机后，可接收伙伴请求并明确批准。",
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
                        PhoneIconButton("copy", size = 34.dp, iconSize = 20.dp) {
                            state.snapshot.phoneHostCopy()?.let { id ->
                                clipboard.setText(AnnotatedString(id))
                                state.toast("设备 ID 已复制")
                            }
                        }
                    }
                    RowDivider()
                    HostRow(
                        label = "验证码",
                        value = "使用明确批准",
                    ) {
                        Box(Modifier.guide(GuideTargetIds.ASSIST_REFRESH)) {
                            PhoneIconButton("refresh", size = 34.dp, iconSize = 20.dp) { state.refreshHostCode() }
                        }
                    }
                }
                PText(
                    if (state.host.allow) "设备 ID 由 $home 分配，监听剩余 ${((host?.listeningUntil ?: 0) - state.snapshot.nowMillis / 1000).coerceAtLeast(0)} 秒。" else "监听已关闭，开启后接收新的协助请求。",
                    PhoneType.caption,
                    c.onSurface2,
                    Modifier.padding(top = 12.dp),
                )
            }
        }
        ErrorText(state.snapshot.account.notice?.message ?: host?.notice?.message ?: state.actionError)
        if (state.tsLoggedIn) PhoneCard(Modifier.padding(top = 16.dp).prototypeEnter(2)) {
            PhoneRow("允许 Tailnet 伙伴请求远控", sub = state.snapshot.tailnetApproval.address ?: "同一 Tailnet 内明确审批") {
                PhoneSwitch(state.snapshot.tailnetApproval.listening, enabled = !state.snapshot.tailnetApproval.busy,
                    onToggle = { state.perform(UiAction.ListenTailnet(!state.snapshot.tailnetApproval.listening)) })
            }
            ErrorText(state.snapshot.tailnetApproval.notice?.message)
        }
        PhoneButton("查看协助请求", Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(3), primary = false) { state.push(PhoneModal.Approvals()) }
    }
}

@Composable
private fun HostRow(label: String, value: String, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PText(label, PhoneType.caption, OreachTheme.colors.onSurface2)
            Spacer(Modifier.height(3.dp))
            PText(value, PhoneType.pageName.copy(fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 1.5.sp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
