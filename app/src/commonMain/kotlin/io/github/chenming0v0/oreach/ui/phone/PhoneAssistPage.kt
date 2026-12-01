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
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
fun PhoneAssistPage(state: PhoneUiState) {
    val c = OreachTheme.colors
    val signed = state.identities().isNotEmpty()
    val ready = state.normalizeId(state.partnerId).length >= 6
    val home = state.hostHome()
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
    ) {
        LargeTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 20.dp),
        ) {
            PText("远控伙伴设备", PhoneType.dialogTitle.copy(fontSize = 19.sp))
            Spacer(Modifier.height(10.dp))
            PText("通过伙伴设备的【设备 ID】及【验证码】发起远程控制", PhoneType.bodyTight, c.onSurface2)
            Spacer(Modifier.height(20.dp))
            PText("伙伴的设备 ID", PhoneType.label, c.onSurface2)
            Spacer(Modifier.height(8.dp))
            PhoneTextField(
                value = state.partnerId,
                onValueChange = { state.partnerId = it },
                placeholder = "请输入设备 ID",
                numeric = true,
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
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogLink("最近连接") { state.push(PhoneModal.Recent()) }
                Box(Modifier.padding(horizontal = 11.dp).width(1.dp).height(16.dp).background(c.onSurface3.copy(alpha = 0.5f)))
                DialogLink("收藏设备") { state.push(PhoneModal.Favorites()) }
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(24.dp)).background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 20.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PText("允许远控本机", PhoneType.dialogTitle.copy(fontSize = 19.sp), modifier = Modifier.weight(1f))
                if (home != null) {
                    PhoneSwitch(state.host.allow, onToggle = { state.host.allow = !state.host.allow })
                }
            }
            if (home == null) {
                Spacer(Modifier.height(12.dp))
                PText(
                    if (signed) "只登录 Tailscale 时没有设备 ID，需要官方账号或自己的服务器来分配。"
                    else "登录后会给本机分配设备 ID，对方用设备 ID 和验证码就能远控本机。",
                    PhoneType.small, c.onSurface2,
                )
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(top = 16.dp)
                        .graphicsLayer { alpha = if (state.host.allow) 1f else 0.4f }
                        .clip(RoundedCornerShape(16.dp)).background(c.surface2),
                ) {
                    HostRow(
                        label = "本机设备 ID",
                        value = state.host.id,
                    ) {
                        PhoneIconButton("copy", size = 34.dp, iconSize = 20.dp) {
                            clipboard.setText(AnnotatedString(state.host.id))
                            state.toast("设备 ID 已复制")
                        }
                    }
                    RowDivider()
                    HostRow(
                        label = "验证码",
                        value = if (state.host.show) state.host.code else "••••••",
                    ) {
                        PhoneIconButton(if (state.host.show) "eye-off" else "eye", size = 34.dp, iconSize = 20.dp) { state.host.show = !state.host.show }
                        PhoneIconButton("refresh", size = 34.dp, iconSize = 20.dp) { state.refreshHostCode() }
                    }
                }
                PText(
                    if (state.host.allow) "设备 ID 由 $home 分配，把它和验证码告诉对方即可。" else "已关闭，其他设备无法远控本机。",
                    PhoneType.caption,
                    c.onSurface2,
                    Modifier.padding(top = 12.dp),
                )
            }
        }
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
