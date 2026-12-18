// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.AssistCode
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssistPage(model: DesktopModel) {
    val c = OreachTheme.colors
    val signed = model.identities().isNotEmpty()
    val tailscaleOnly = signed && model.tsLoggedIn && !model.officialLoggedIn && model.servers.none { it.loggedIn }
    val profiles = model.snapshot.assistanceProfiles()
    val source = profiles.firstOrNull { it.id == model.assistProfileId } ?: profiles.firstOrNull()
    val ready = source != null && model.partnerId.length == 9 && model.snapshot.connection.canStart
    val local = model.snapshot.hostProfile()
    val invite = model.invitation
    val activeCode = invite?.takeIf { it.expiresAt > model.snapshot.nowMillis / 1000 }?.code
    val allowed = model.host.allow && activeCode != null
    fun setInvitation(disable: Boolean, custom: String? = invite?.custom, customOnly: Boolean = invite?.customOnly == true) {
        val profile = local ?: return
        if (model.issuingInvitation) return
        model.issuingInvitation = true
        model.perform(UiAction.IssueAssistCode(profile.profileId, disable, custom, customOnly)) { result ->
            model.issuingInvitation = false
            if (result is UiResult.Completed && model.snapshot.hostProfile()?.accountId == profile.accountId &&
                model.snapshot.hostProfile()?.profileId == profile.profileId) {
                model.invitation = result.assistCode
                model.host = model.host.copy(show = false)
            }
        }
    }
    val clipboard = LocalClipboardManager.current
    val home = model.hostHome()
    val recentChips = model.recent
    DPageColumn {
        DPageTitle("远程协助", desktopStyle = true)
        Column(Modifier.fillMaxWidth().prototypeEnter(0).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                DTxt("本设备", Modifier.semantics { heading() }, size = 17.sp, weight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                if (home != null) {
                    DTxt("允许他人远程协助", color = c.onSurface2, size = 14.sp)
                    Spacer(Modifier.width(10.dp))
                    DSwitch(allowed, { setInvitation(disable = !it) })
                }
            }
            DDivider()
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 20.dp)) {
                if (home == null) {
                    DTxt(
                        if (tailscaleOnly) "登录同一 Tailscale 账号的设备可直接连接本机。"
                        else if (signed) "本机尚未注册，请查看服务器状态。"
                        else "登录后，同账号的设备可直接连接本机。",
                        modifier = Modifier.guide(GuideTargetIds.ASSIST_TS_ONLY).padding(top = 12.dp),
                        color = c.onSurface2, size = 13.5.sp, lineHeight = 22.275.sp,
                    )
                } else {
                    if (allowed) AssistModePicker(invite, model.issuingInvitation, model.refreshPolicy) { code, only -> setInvitation(false, code, only) }
                    val account: @Composable () -> Unit = {
                        HostValue("本设备 ID", invite?.assistId?.chunked(3)?.joinToString(" ") ?: "待生成")
                    }
                    val code: @Composable () -> Unit = {
                        Column {
                            DTxt("设备验证码", color = c.onSurface2, size = 12.5.sp, modifier = Modifier.padding(bottom = 6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (activeCode == null) {
                                    DTxt(if (model.issuingInvitation) "正在生成…" else "••••••••••", color = c.onSurface2, size = 15.sp,
                                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else {
                                    DTxt(if (model.host.allow && model.host.show) activeCode else "••••••••••", size = 26.sp, weight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, letterSpacing = 1.5.sp)
                                }
                                Spacer(Modifier.width(8.dp))
                                if (model.host.allow && activeCode != null) DIconButton(if (model.host.show) "eye-off" else "eye",
                                    onClick = { model.host = model.host.copy(show = !model.host.show) }, iconSize = 18.dp,
                                    tint = c.onSurface2, label = if (model.host.show) "隐藏设备验证码" else "显示设备验证码")
                                if (invite?.customOnly != true) DIconButton("refresh", onClick = if (!allowed || model.issuingInvitation) null else ({ setInvitation(false) }),
                                    iconSize = 18.dp, tint = c.onSurface2, label = "生成或刷新设备验证码")
                            }
                        }
                    }
                    val share: @Composable () -> Unit = {
                        DSmallButton("复制并分享", enabled = model.host.allow && activeCode != null && invite?.assistId != null, leadingIcon = "share") {
                            val text = invite?.takeIf { it.assistId != null }?.invitation() ?: return@DSmallButton
                            runCatching { clipboard.setText(AnnotatedString(text)) }
                                .onSuccess { model.showToast("设备 ID 和验证码已复制，可以发给伙伴") }
                                .onFailure { model.showToast("剪贴板写入失败") }
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().guide(GuideTargetIds.ASSIST_HOST)
                        .then(if (!allowed) Modifier.alpha(0.45f) else Modifier)) {
                        if (maxWidth >= 720.dp) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Bottom) {
                                Box(Modifier.weight(1f)) { account() }
                                Box(Modifier.weight(1.3f)) { code() }
                                share()
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                account()
                                code()
                                share()
                            }
                        }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = 16.dp).prototypeEnter(1).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                DTxt("远控伙伴设备", Modifier.semantics { heading() }, size = 17.sp, weight = FontWeight.SemiBold)
                DTxt(if (tailscaleOnly) "仅登录 Tailscale 时，请从「全部设备」连接伙伴" else "输入伙伴在同一台服务器上的设备 ID",
                    modifier = Modifier.padding(top = 4.dp), color = c.onSurface2, size = 13.sp)
            }
            DDivider()
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 20.dp)) {
                if (profiles.size > 1) {
                    DTxt("协助账号", color = c.onSurface2, size = 13.5.sp, modifier = Modifier.padding(bottom = 8.dp))
                    FlowRow(Modifier.fillMaxWidth().padding(bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        profiles.forEach { profile ->
                            val selected = profile.id == source?.id
                            DHoverBox(shape = RoundedCornerShape(10.dp), selected = true,
                                selectedColor = if (selected) c.primaryWeak else c.surface2,
                                onClick = { model.assistProfileId = profile.id }) {
                                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (selected) DIcon("check", 14.dp, c.primary, 2f)
                                    DTxt("${profile.sourceName} · ${profile.username}", color = if (selected) c.primary else c.onSurface, size = 13.5.sp)
                                }
                            }
                        }
                    }
                }
                DTxt("伙伴设备 ID", color = c.onSurface2, size = 13.5.sp, modifier = Modifier.padding(bottom = 8.dp))
                Row(Modifier.widthIn(max = 452.dp).fillMaxWidth().guide(GuideTargetIds.ASSIST_FIELD),
                    verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DTextField(model.partnerId, { raw -> model.partnerId = raw.filter { it in '0'..'9' }.take(9) },
                        Modifier.weight(1f), placeholder = "请输入九位设备 ID", background = c.surface2)
                    if (tailscaleOnly) {
                        DPrimaryButton("去全部设备", Modifier.width(120.dp)) { model.view = DesktopView.All }
                    } else if (signed) {
                        DPrimaryButton("连接", Modifier.width(120.dp), enabled = ready) {
                            openAssist(model, model.partnerId)
                        }
                    } else {
                        DPrimaryButton("登录后连接", Modifier.width(120.dp)) { model.openModal(LoginPickModal()) }
                    }
                }
                model.snapshot.connection.notice?.message?.let {
                    DTxt(it, Modifier.padding(top = 7.dp), color = c.onSurface2, size = 12.5.sp, lineHeight = 18.75.sp)
                }
                Column(Modifier.fillMaxWidth().guide(GuideTargetIds.ASSIST_RECENT)) {
                    DDivider(Modifier.padding(top = 22.dp))
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        DTxt("最近连接", size = 14.5.sp, weight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        if (recentChips.isNotEmpty()) {
                            Row(Modifier.clickable { model.perform(UiAction.ClearRecent) }, verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                DIcon("trash", 15.dp, c.primary, 1.8f)
                                DTxt("清除记录", color = c.primary, size = 13.sp)
                            }
                        }
                    }
                    if (recentChips.isEmpty()) {
                        DTxt("还没有记录", color = c.onSurface2, size = 12.5.sp)
                    } else {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
    Row(Modifier.height(34.dp).clip(RoundedCornerShape(10.dp)).background(c.surface2).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        DHoverBox(Modifier.height(28.dp).width(23.dp).semantics { contentDescription = if (fav) "取消收藏" else "收藏" },
            shape = RoundedCornerShape(6.dp), onClick = { model.toggleFavorite(id) }) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                DIcon("star", 15.dp, if (fav) Color(0xFFF5A524) else c.onSurface3, 1.8f)
            }
        }
        DHoverBox(Modifier.height(28.dp).weight(1f, fill = false), shape = RoundedCornerShape(6.dp), onClick = {
            if (device.profileId == TAILSCALE_IDENTITY) {
                model.showToast("Tailnet 设备请在全部设备中连接")
            } else if (model.snapshot.projectDevices().any { it.key == device.trustKey }) {
                model.perform(UiAction.ConnectDevice(device, UiSessionMode.Control))
            } else {
                model.partnerId = device.name.takeIf { it.matches(Regex("[0-9]{9}")) } ?: device.id
                model.assistProfileId = device.profileId
            }
        }) {
            Box(Modifier.fillMaxHeight().padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                DTxt(device.id, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DHoverBox(Modifier.height(28.dp).width(21.dp).semantics { contentDescription = "删除" },
            shape = RoundedCornerShape(6.dp), onClick = { model.perform(UiAction.RemoveRecent(device)) }) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { DIcon("close", 13.dp, c.onSurface2, 2f) }
        }
    }
}

@Composable
private fun HostValue(label: String, value: String) {
    Column {
        DTxt(label, color = OreachTheme.colors.onSurface2, size = 12.5.sp, modifier = Modifier.padding(bottom = 6.dp))
        DTxt(value, size = 26.sp, weight = FontWeight.Bold, letterSpacing = 1.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
