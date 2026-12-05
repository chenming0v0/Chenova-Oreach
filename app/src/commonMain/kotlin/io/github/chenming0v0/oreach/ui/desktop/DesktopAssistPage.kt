// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import io.github.chenming0v0.oreach.domain.AssistCode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.integration.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssistPage(model: DesktopModel) {
    val c = OreachTheme.colors
    val signed = model.identities().isNotEmpty()
    val tailscaleOnly = signed && model.tsLoggedIn && !model.officialLoggedIn && model.servers.none { it.loggedIn }
    val ready = model.partnerId.isNotBlank() && !tailscaleOnly
    val mainProfile = model.snapshot.hostProfile()
    val assistRoutes = mainProfile?.let { model.snapshot.assistRoutes(it.profileId) }.orEmpty()
    var selectedLine by remember(mainProfile?.profileId) { mutableStateOf(assistRoutes.firstOrNull()?.id) }
    val activeLine = assistRoutes.firstOrNull { it.id == selectedLine } ?: assistRoutes.firstOrNull()
    var helperAccount by remember(mainProfile?.profileId) { mutableStateOf("") }
    var verification by remember(mainProfile?.profileId) { mutableStateOf("") }
    var localCode by remember(mainProfile?.profileId) { mutableStateOf<AssistCode?>(null) }
    val clipboard = LocalClipboardManager.current
    val home = model.hostHome()
    val recentChips = model.recent
    DPageColumn {
        DPageTitle("远程协助", desktopStyle = true)
        Column(
            Modifier.fillMaxWidth().prototypeEnter(0).clip(RoundedCornerShape(18.dp)).background(c.surface),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                DTxt("本设备", Modifier.semantics { heading() }, size = 17.sp, weight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))

            }
            DDivider()
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 16.dp)) {
                if (home == null) {
                    DTxt(
                        if (tailscaleOnly) "登录同一 Tailscale 账号的设备可直接连接本机。"
                        else if (signed) "本机尚未注册，请查看服务器状态。"
                        else "登录后，同账号的设备可直接连接本机。",
                        modifier = Modifier.guide(GuideTargetIds.ASSIST_TS_ONLY).padding(top = 12.dp),
                        color = c.onSurface2, size = 13.5.sp,
                    )
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).guide(GuideTargetIds.ASSIST_HOST)
                            .then(if (!model.host.allow) Modifier.alpha(0.4f) else Modifier)) {
                            HostRow("本设备 ID", model.host.id, wrapValue = true, trailing = {})
                        }
                        DSmallButton("复制设备 ID") {
                            val id = model.host.id
                            if (id.isNotBlank()) runCatching { clipboard.setText(AnnotatedString(id)) }
                                .onSuccess { model.showToast("设备 ID 已复制") }.onFailure { model.showToast("剪贴板写入失败") }
                        }
                    }
                    mainProfile?.let { profile ->
                        DSmallButton("生成本机协助验证码") {
                            model.perform(UiAction.IssueAssistCode(profile.profileId)) { result -> localCode = (result as? UiResult.Completed)?.assistCode }
                        }
                        localCode?.takeIf { it.expiresAt > model.snapshot.nowMillis / 1000 }?.let { code ->
                            val username = model.snapshot.orderedIdentities().find { it.id == profile.profileId }?.username.orEmpty()
                            HostRow("协助账号与设备验证码", "$username  ${code.code}", trailing = {})
                        }
                    }
                    DTxt(if (model.host.allow) "设备 ID 由 $home 分配，同账号可直接连接。" else "正在准备本机连接。",
                        modifier = Modifier.padding(top = 12.dp), color = c.onSurface2, size = 12.5.sp)
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .prototypeEnter(1)
                .clip(RoundedCornerShape(18.dp))
                .background(c.surface),
        ) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                DTxt("远控伙伴设备", Modifier.semantics { heading() }, size = 17.sp, weight = FontWeight.SemiBold)
                DTxt(if (tailscaleOnly) "仅登录 Tailscale 时，请从「全部设备」连接伙伴" else "选择账号来源后连接该账号下的设备",
                    modifier = Modifier.padding(top = 4.dp), color = c.onSurface2, size = 13.sp)
            }
            DDivider()
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 20.dp)) {
                DTxt("伙伴的设备 ID", color = c.onSurface2, size = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
                Row(Modifier.widthIn(max = 452.dp).fillMaxWidth().guide(GuideTargetIds.ASSIST_FIELD),
                    verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DTextField(
                        model.partnerId,
                        { raw -> model.partnerId = raw },
                        Modifier.weight(1f),
                        placeholder = "请输入设备 ID",
                        background = c.surface2,
                    )
                    if (tailscaleOnly) {
                        DPrimaryButton("去全部设备", Modifier.width(120.dp), height = 50.dp) { model.view = DesktopView.All }
                    } else if (signed) {
                        DPrimaryButton("连接", Modifier.width(120.dp), enabled = ready, height = 50.dp) {
                            openAssist(model, model.partnerId)
                        }
                    } else {
                        DPrimaryButton("登录后连接", Modifier.width(120.dp), height = 50.dp) { model.openModal(LoginPickModal()) }
                    }
                }
                mainProfile?.let { profile ->
                    DTxt("跨账号协助", modifier = Modifier.padding(top = 16.dp), size = 14.sp)
                    DTextField(helperAccount, { helperAccount = it }, Modifier.fillMaxWidth(), placeholder = "对方账号")
                    DTextField(verification, { verification = it }, Modifier.fillMaxWidth(), placeholder = "对方设备的验证码")
                    activeLine?.let { line ->
                        DSmallButton("线路 · ${line.label}") { selectedLine = assistRoutes[(assistRoutes.indexOf(line) + 1) % assistRoutes.size].id }
                    }
                    DPrimaryButton("开始协助", enabled = helperAccount.isNotBlank() && verification.trim().length == 10) {
                        model.perform(UiAction.ConnectAssist(profile.profileId, helperAccount, verification, activeLine?.id)) { result ->
                            if (result is UiResult.Accepted) verification = ""
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().guide(GuideTargetIds.ASSIST_RECENT)) {
                    DDivider(Modifier.padding(top = 16.dp))
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        DTxt("最近连接", size = 14.5.sp, weight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        if (recentChips.isNotEmpty()) {
                            Row(Modifier.clickable { model.perform(UiAction.ClearRecent) }, verticalAlignment = Alignment.CenterVertically) {
                                DIcon("trash", 15.dp, c.primary, 1.8f)
                                Spacer(Modifier.width(4.dp))
                                DTxt("清除记录", color = c.primary, size = 13.5.sp)
                            }
                        }
                    }
                    if (recentChips.isEmpty()) {
                        DTxt("还没有记录", modifier = Modifier.padding(top = 10.dp), color = c.onSurface3, size = 13.5.sp)
                    } else {
                        FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            recentChips.forEach { r ->
                                val id = r.deviceId ?: return@forEach
                                key(id) { RecentChip(model, id) }
                            }
                        }
                    }
                }
            }
        }

    }
}

@Composable
private fun RecentChip(model: DesktopModel, id: String) {
    val c = OreachTheme.colors
    val fav = model.favorites.any { it.id == id }
    val device = model.savedDevice(id) ?: return
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(c.surface2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).semantics { contentDescription = if (fav) "取消收藏" else "收藏" }.clickable(role = Role.Button) {
            model.toggleFavorite(id)
        }, contentAlignment = Alignment.Center) {
            DIcon("star", 15.dp, if (fav) Color(0xFFF5A524) else c.onSurface2, 1.8f)
        }
        DTxt(
            device.id,
            modifier = Modifier.weight(1f, fill = false).clickable {
                if (device.profileId == TAILSCALE_IDENTITY) {
                    model.showToast("Tailnet 设备请在全部设备中连接")
                } else {
                    model.partnerId = device.id
                    model.assistProfileId = device.profileId
                }
            }.padding(end = 2.dp),
            size = 14.sp, maxLines = 1,
        )
        Box(Modifier.size(32.dp).semantics { contentDescription = "删除" }
            .clickable(role = Role.Button) { model.perform(UiAction.RemoveRecent(device)) }, contentAlignment = Alignment.Center) {
            DIcon("close", 13.dp, c.onSurface2, 2f)
        }
    }
}

@Composable
private fun HostRow(label: String, value: String, wrapValue: Boolean = false, trailing: @Composable () -> Unit) {
    val c = OreachTheme.colors
    val insets = if (wrapValue) Modifier.padding(vertical = 4.dp) else
        Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
    Row(Modifier.fillMaxWidth().then(insets), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            DTxt(label, color = c.onSurface2, size = 12.5.sp)
            val displayValue = if (wrapValue) value.chunked(4).joinToString("\u200B") else value
            DTxt(text = displayValue, modifier = Modifier.padding(top = 3.dp), size = 19.sp, weight = FontWeight.SemiBold)
        }
        trailing()
    }
}
