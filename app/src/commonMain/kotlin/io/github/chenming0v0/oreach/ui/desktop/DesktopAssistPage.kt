// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlin.random.Random

@Composable
fun AssistPage(model: DesktopModel) {
    val c = OreachTheme.colors
    val signed = model.identities().isNotEmpty()
    val ready = model.partnerId.filter { !it.isWhitespace() }.length >= 6
    val home = model.hostHome()
    val recentChips = model.recent.filter { it.partnerId != null }
    DPageColumn {
        DPageTitle("远程协助")
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface).padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 20.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DTxt("本设备", size = 19.sp, weight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                if (home != null) {
                    DTxt("允许他人远程协助", color = c.onSurface2, size = 13.5.sp)
                    Spacer(Modifier.width(10.dp))
                    DSwitch(
                        model.host.allow,
                        onChange = { on -> model.host = model.host.copy(allow = on) },
                        modifier = Modifier.guide(GuideTargetIds.ASSIST_TOGGLE),
                    )
                }
            }
            if (home == null) {
                DTxt(
                    if (signed) "只登录 Tailscale 时没有设备 ID，需要官方账号或自己的服务器来分配。"
                    else "登录后会给本机分配设备 ID，对方用设备 ID 和验证码就能远控本机。",
                    modifier = Modifier.guide(GuideTargetIds.ASSIST_TS_ONLY).padding(top = 14.dp, bottom = 4.dp),
                    color = c.onSurface2, size = 13.5.sp,
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .guide(GuideTargetIds.ASSIST_HOST)
                        .padding(top = 16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.surface2)
                        .then(if (!model.host.allow) Modifier.alpha(0.4f) else Modifier),
                ) {
                    HostRow("本设备 ID", model.host.id, trailing = {})
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
                    HostRow("验证码", if (model.host.show) model.host.code else "••••••", trailing = {
                        DIconButton(if (model.host.show) "eye-off" else "eye", onClick = { model.host = model.host.copy(show = !model.host.show) }, iconSize = 20.dp, tint = c.onSurface)
                        Box(Modifier.guide(GuideTargetIds.ASSIST_REFRESH)) {
                            DIconButton("refresh", onClick = {
                                val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
                                val code = (1..6).map { chars[Random.nextInt(chars.length)] }.joinToString("")
                                model.host = model.host.copy(code = code, show = true)
                                model.showToast("验证码已刷新")
                            }, iconSize = 20.dp, tint = c.onSurface)
                        }
                    })
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    DTxt(
                        if (model.host.allow) "设备 ID 由 $home 分配，验证码可以随时刷新。" else "已关闭，其他设备无法远控本机。",
                        modifier = Modifier.weight(1f),
                        color = c.onSurface2, size = 12.5.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    DSmallButton("复制并分享") { model.showToast("设备 ID 和验证码已复制，可以直接发给对方") }
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(c.surface)
                .padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 20.dp),
        ) {
            DTxt("远控伙伴设备", size = 19.sp, weight = FontWeight.SemiBold)
            DTxt("通过伙伴设备的【设备 ID】及【验证码】发起远程控制", modifier = Modifier.padding(top = 8.dp, bottom = 18.dp), color = c.onSurface2, size = 14.sp)
            DTxt("伙伴的设备 ID", color = c.onSurface2, size = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DTextField(
                    model.partnerId,
                    { raw -> model.partnerId = raw.filter { it.isDigit() || it == ' ' }.take(11) },
                    Modifier.weight(1f).guide(GuideTargetIds.ASSIST_FIELD),
                    placeholder = "请输入设备 ID",
                )
                if (signed) {
                    DPrimaryButton("连接", Modifier.width(180.dp), enabled = ready, height = 50.dp) {
                        openAssist(model, model.partnerId)
                    }
                } else {
                    DPrimaryButton("登录后连接", Modifier.width(180.dp), height = 50.dp) { model.openModal(LoginPickModal()) }
                }
            }
            Column(Modifier.fillMaxWidth().guide(GuideTargetIds.ASSIST_RECENT)) {
                Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    DTxt("最近连接", color = c.onSurface2, size = 13.5.sp, weight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    if (recentChips.isNotEmpty()) {
                        Row(Modifier.clickable { model.recent.removeAll { it.partnerId != null } }, verticalAlignment = Alignment.CenterVertically) {
                            DIcon("trash", 15.dp, c.primary, 1.8f)
                            Spacer(Modifier.width(4.dp))
                            DTxt("清除记录", color = c.primary, size = 13.5.sp)
                        }
                    }
                }
                if (recentChips.isEmpty()) {
                    DTxt("还没有记录", modifier = Modifier.padding(top = 12.dp), color = c.onSurface3, size = 13.5.sp)
                } else {
                    DScrollRow(Modifier.padding(top = 10.dp), content = {
                        recentChips.forEach { r ->
                            RecentChip(
                                model = model,
                                id = r.partnerId ?: return@forEach,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                    })
                }
            }
        }
    }
}

@Composable
private fun RecentChip(model: DesktopModel, id: String) {
    val c = OreachTheme.colors
    val fav = model.favorites.any { it.id.replace(" ", "") == id.replace(" ", "") }
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(c.surface2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clickable {
            val index = model.favorites.indexOfFirst { it.id.replace(" ", "") == id.replace(" ", "") }
            if (index >= 0) model.favorites.removeAt(index)
            else model.favorites += FavoriteEntry((model.recent.firstOrNull { it.partnerId == id }?.name ?: "伙伴 $id"), id)
            model.showToast(if (index >= 0) "已取消收藏" else "已收藏")
        }, contentAlignment = Alignment.Center) {
            DIcon("star", 15.dp, if (fav) Color(0xFFF5A524) else c.onSurface2, 1.8f)
        }
        DTxt(
            id,
            modifier = Modifier.clickable { model.partnerId = id }.padding(end = 2.dp),
            size = 14.sp, maxLines = 1,
        )
        Box(Modifier.size(32.dp).clickable { model.recent.removeAll { it.partnerId == id } }, contentAlignment = Alignment.Center) {
            DIcon("close", 13.dp, c.onSurface2, 2f)
        }
    }
}

@Composable
private fun HostRow(label: String, value: String, trailing: @Composable () -> Unit) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            DTxt(label, color = c.onSurface2, size = 12.5.sp)
            DTxt(value, modifier = Modifier.padding(top = 3.dp), size = 22.sp, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}
