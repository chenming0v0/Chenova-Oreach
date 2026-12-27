// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.github.chenming0v0.oreach.domain.validCustomCode
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeSwitch

private enum class HostMenu { Mode, Refresh, Policy, Custom, Both }

@Composable
internal fun RowScope.AssistHostHeader(host: AssistHostState?, allowed: Boolean, phone: Boolean) {
    val c = OreachTheme.colors
    DTxt("本设备", Modifier.weight(1f).alpha(if (allowed || host == null) 1f else 0.52f).semantics { heading() },
        size = if (phone) 19.sp else 17.sp, weight = FontWeight.SemiBold)
    if (host != null) {
        DTxt("允许他人远程协助", size = 13.sp, color = c.onSurface2)
        Spacer(Modifier.width(8.dp))
        Box {
            var reenter by remember(host) { mutableStateOf(false) }
            PrototypeSwitch(allowed, { enable ->
                if (enable && host.mode != AssistMode.Temporary) reenter = true
                else host.request(disable = !enable)
            }, Modifier.semantics { contentDescription = "允许他人远程协助" }, enabled = !host.busy)
            if (reenter) HostPopup({ reenter = false }) {
                CustomEditor("") { code ->
                    reenter = false
                    host.request(false, code, host.mode == AssistMode.Custom)
                }
            }
        }
    }
}

@Composable
internal fun AssistHostBody(host: AssistHostState, allowed: Boolean, phone: Boolean, modifier: Modifier,
    notify: (String) -> Unit) = key(host) {
    val c = OreachTheme.colors
    val invite = host.invitation
    val enabled = allowed && !host.busy && invite != null
    var shown by remember(invite, enabled) { mutableStateOf(false) }
    var menu by remember(invite, enabled) { mutableStateOf<HostMenu?>(null) }
    val clipboard = LocalClipboardManager.current
    fun copy(value: String?) {
        if (!enabled || value == null || host.invitation !== invite) return
        runCatching { clipboard.setText(AnnotatedString(value)) }
            .onSuccess { notify("已复制") }.onFailure { notify("剪贴板写入失败") }
    }
    val id: @Composable () -> Unit = {
        Column {
            DTxt("本设备 ID", color = c.onSurface2, size = 12.5.sp, lineHeight = 20.sp)
            DTxt(host.publicId?.chunked(3)?.joinToString(" ") ?: "待生成",
                Modifier.clickable(enabled = enabled, role = Role.Button) { copy(host.publicId) }
                    .semantics { contentDescription = "复制设备 ID" }, size = 25.sp, lineHeight = 38.sp,
                weight = FontWeight.Bold, letterSpacing = 1.sp, maxLines = 1)
        }
    }
    val verification: @Composable () -> Unit = {
        Column {
            Box {
                Row(Modifier.height(20.dp).clickable(enabled = enabled, role = Role.Button) { menu = HostMenu.Mode },
                    verticalAlignment = Alignment.CenterVertically) {
                    DTxt("验证方式：${host.mode.label}", size = 12.5.sp, color = c.onSurface2, maxLines = 1)
                    DIcon("chev-d", 14.dp, c.onSurface2)
                }
                if (menu != null && menu != HostMenu.Refresh && menu != HostMenu.Policy) {
                    HostPopup({ menu = null }) {
                        if (menu == HostMenu.Mode) {
                            AssistMode.entries.forEach { mode ->
                                PopoverItem(if (host.mode == mode) "check" else "shield", mode.label) {
                                    menu = when (mode) {
                                        AssistMode.Temporary -> { host.request(false); null }
                                        AssistMode.Custom -> HostMenu.Custom
                                        AssistMode.Both -> HostMenu.Both
                                    }
                                }
                            }
                        } else {
                            CustomEditor(invite?.custom.orEmpty()) { code ->
                                host.request(false, code, menu == HostMenu.Custom)
                                menu = null
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(38.dp), verticalAlignment = Alignment.CenterVertically) {
                val code = if (enabled && shown) invite?.code.orEmpty() else "••••••••••"
                DTxt(code, Modifier.weight(1f), size = if (code.length > 10) 15.sp else 24.sp,
                    weight = FontWeight.Bold, maxLines = 1, lineHeight = 36.sp)
                HostIcon(if (shown) "eye-off" else "eye", if (shown) "隐藏设备验证码" else "显示设备验证码", enabled) { shown = !shown }
                if (host.mode != AssistMode.Custom) Box {
                    HostIcon("gear", "刷新设置", enabled) { menu = HostMenu.Refresh }
                    if (menu == HostMenu.Refresh || menu == HostMenu.Policy) HostPopup({ menu = null }) {
                        if (menu == HostMenu.Refresh) {
                            PopoverItem("refresh", "立即刷新") { menu = null; host.request(false, invite?.custom) }
                            PopoverItem("gear", if (host.automatic) "每次远控结束刷新" else "手动刷新") { menu = HostMenu.Policy }
                        } else {
                            for (automatic in listOf(true, false)) {
                                PopoverItem(if (automatic == host.automatic) "check" else "gear", if (automatic) "每次远控结束" else "手动刷新") {
                                    host.automatic = automatic
                                    menu = null
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                if (host.mode != AssistMode.Custom) {
                    val prefix = if (host.mode == AssistMode.Both) "临时 · " else ""
                    DTxt(prefix + if (host.automatic) "每次远控结束刷新" else "手动刷新", size = 12.sp, color = c.onSurface2)
                }
                if (host.mode != AssistMode.Temporary) DTxt("修改自定义验证码", Modifier.clickable(enabled = enabled) {
                    menu = if (host.mode == AssistMode.Custom) HostMenu.Custom else HostMenu.Both
                }, size = 12.sp, color = if (enabled) c.primary else c.onSurface2)
            }
        }
    }
    val share: @Composable () -> Unit = {
        DSmallButton("复制并分享", if (phone) Modifier.fillMaxWidth() else Modifier,
            enabled = enabled && invite?.assistId != null, leadingIcon = "share") { copy(invite?.invitation()) }
    }
    BoxWithConstraints(modifier.fillMaxWidth().alpha(if (allowed) 1f else 0.52f)) {
        if (!phone && maxWidth >= 650.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(bottom = 20.dp)) { id() }
                Box(Modifier.weight(1.45f)) { verification() }
                share()
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { id(); verification(); share() }
    }
}

@Composable
private fun CustomEditor(initial: String, save: (String) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    DTextField(draft, { draft = it.take(16) }, Modifier.fillMaxWidth(),
        placeholder = "8–16 位英文字母和数字", password = true)
    DSmallButton("保存", Modifier.fillMaxWidth(), enabled = validCustomCode(draft)) { save(draft) }
}

@Composable
private fun HostIcon(icon: String, label: String, enabled: Boolean, click: () -> Unit) {
    Box(Modifier.size(34.dp).clickable(enabled = enabled, role = Role.Button, onClick = click)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        DIcon(icon, 18.dp, OreachTheme.colors.onSurface2)
    }
}

@Composable
private fun HostPopup(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Popup(popupPositionProvider = FavoriteMenuPosition, onDismissRequest = dismiss, properties = PopupProperties(focusable = true)) {
        val shape = RoundedCornerShape(10.dp)
        Column(Modifier.padding(6.dp).width(248.dp).shadow(6.dp, shape).background(OreachTheme.colors.dialog, shape).padding(6.dp), content = content)
    }
}
