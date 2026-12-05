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
    val profiles = model.snapshot.assistanceProfiles()
    val source = profiles.firstOrNull { it.id == model.assistProfileId } ?: profiles.firstOrNull()
    val ready = source != null && model.partnerUsername.isNotBlank() && model.partnerDeviceCode.length == 10 && model.snapshot.connection.canStart
    val local = model.snapshot.hostProfile()
    val owner = profiles.firstOrNull { it.id == local?.profileId }
    val routes = source?.let { model.snapshot.assistRoutes(it.id) }.orEmpty()
    var selectedRoute by remember(source?.id) { mutableStateOf(routes.firstOrNull()?.id) }
    val line = routes.firstOrNull { it.id == selectedRoute } ?: routes.firstOrNull()
    var invite by remember(local?.profileId) { mutableStateOf<AssistCode?>(null) }
    val activeCode = invite?.takeIf { it.expiresAt > model.snapshot.nowMillis / 1000 }?.code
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
                            HostRow("我的账号", owner?.username.orEmpty(), trailing = {})
                            HostRow("设备验证码", activeCode ?: "请生成协助验证码", wrapValue = true, trailing = {})
                        }
                        DSmallButton("复制设备验证码") {
                            val id = activeCode.orEmpty()
                            if (id.isNotBlank()) runCatching { clipboard.setText(AnnotatedString(id)) }
                                .onSuccess { model.showToast("设备验证码已复制") }.onFailure { model.showToast("剪贴板写入失败") }
                        }
                    }
                    local?.let { profile -> DSmallButton("生成本机协助验证码") {
                        model.perform(UiAction.IssueAssistCode(profile.profileId)) { result -> invite = (result as? UiResult.Completed)?.assistCode }
                    } }
                    DTxt(if (model.host.allow) "在 $home 登录同一账号可直接连接。" else "正在准备本机连接。",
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
                DTxt(if (tailscaleOnly) "仅登录 Tailscale 时，请从「全部设备」连接伙伴" else "输入伙伴在同一台服务器上的账号和设备验证码",
                    modifier = Modifier.padding(top = 4.dp), color = c.onSurface2, size = 13.sp)
            }
            DDivider()
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 20.dp)) {
                if (profiles.size > 1) ProfileChoice(model, source?.id, includeTailnet = false) { model.assistProfileId = it }
                line?.let { current -> DSmallButton("线路 · ${current.label}") { selectedRoute = routes[(routes.indexOf(current) + 1) % routes.size].id } }
                DTextField(model.partnerUsername, { model.partnerUsername = it }, Modifier.widthIn(max = 452.dp).fillMaxWidth(), placeholder = "伙伴的登录账号", background = c.surface2)
                DTxt("设备验证码", color = c.onSurface2, size = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
                Row(Modifier.widthIn(max = 452.dp).fillMaxWidth().guide(GuideTargetIds.ASSIST_FIELD),
                    verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DTextField(
                        model.partnerDeviceCode,
                        { raw -> model.partnerDeviceCode = raw.trim().uppercase() },
                        Modifier.weight(1f),
                        placeholder = "十位设备验证码",
                        background = c.surface2,
                    )
                    if (tailscaleOnly) {
                        DPrimaryButton("去全部设备", Modifier.width(120.dp), height = 50.dp) { model.view = DesktopView.All }
                    } else if (signed) {
                        DPrimaryButton("连接", Modifier.width(120.dp), enabled = ready, height = 50.dp) {
                            source?.let { model.perform(UiAction.Assist(it.id, model.partnerUsername.trim(), model.partnerDeviceCode, line?.id)) }
                        }
                    } else {
                        DPrimaryButton("登录后连接", Modifier.width(120.dp), height = 50.dp) { model.openModal(LoginPickModal()) }
                    }
                }
                model.snapshot.connection.notice?.message?.let { DTxt(it, color = c.onSurface2, size = 13.sp) }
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
                } else if (model.snapshot.projectDevices().any { it.key == device.trustKey }) {
                    model.perform(UiAction.ConnectDevice(device, UiSessionMode.Control))
                } else {
                    model.partnerUsername = device.name.takeIf { it.matches(Regex("[a-z0-9_]{3,32}")) }.orEmpty()
                    model.partnerDeviceCode = ""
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
