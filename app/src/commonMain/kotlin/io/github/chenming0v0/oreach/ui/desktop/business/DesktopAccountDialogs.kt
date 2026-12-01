// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.dialogShape

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

/* —— 我的账号 —— */
@Composable
internal fun AccountContent(model: DesktopModel, m: AccountModal) {
    val c = OreachTheme.colors
    val ids = model.identities()
    val shown = model.shownIdentity()
    DialogTitle("我的账号")
    DialogDesc("「我的」页默认按 官方服务器 > 自有服务器 > Tailscale 显示")
    DTxt("已登录 ${ids.size}", modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
    Column(Modifier.fillMaxWidth().guide(GuideTargetIds.ACCOUNT_ROWS)) {
        ids.forEachIndexed { index, id ->
            val color = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
            Row(
                Modifier.fillMaxWidth().prototypeEnter(index, PrototypeEnter.DialogItem, id.key).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(22.dp).clip(RoundedCornerShape(7.dp)).background(color), contentAlignment = Alignment.Center) {
                    DIcon("srv", 12.dp, Color.White, 2f)
                }
                Column(Modifier.weight(1f)) {
                    DTxt(id.name, size = 15.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DTxt(id.label + (id.extra?.let { " · $it" } ?: ""), modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (shown != null && shown.key == id.key) DTag("显示中", c.primary)
            }
        }
    }
    val runtime = model.actions as? UiRuntime
    if (runtime != null) key(model.snapshot.account.displayIdentity?.id, model.snapshot.account.passwordDisplayRevision) {
        AccountPassword(model, m, runtime)
    }
    DHoverBox(
        Modifier.fillMaxWidth().guide(GuideTargetIds.ACCOUNT_DISPLAY).padding(horizontal = 8.dp, vertical = 8.dp),
        shape = RoundedCornerShape(10.dp),
        onClick = { m.onHide?.invoke(); model.openModal(DisplayModal()) },
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            DTxt("在「我的」页显示", modifier = Modifier.weight(1f), size = 15.sp)
            DTxt(if (model.displayKey == null || shown == null) "自动" else shown.name, color = c.onSurface2, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
    BtnRow {
        DSecondaryButton("管理登录", Modifier.weight(1f)) {
            model.closeAllModals()
            model.view = DesktopView.Servers
        }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
        DTxt("退出全部登录", color = c.poor, size = 14.sp, modifier = Modifier.clickable { m.onHide?.invoke(); model.submit(m, UiAction.LogoutAll) { model.dismiss(m) } })
    }
}


@Composable
private fun AccountPassword(model: DesktopModel, m: AccountModal, runtime: UiRuntime) {
    val password = rememberUiPasswordState(runtime)
    DisposableEffect(m, password) {
        m.onHide = { password.hide() }
        onDispose { password.hide(); m.onHide = null }
    }
    val active = m.visible && model.modals.lastOrNull() === m
    LaunchedEffect(active) { if (!active) password.hide() }
    val shown = active && password.revealed
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt("已保存的密码", modifier = Modifier.weight(1f), size = 14.sp)
        DSmallButton(if (shown) "隐藏" else "显示") { if (shown) password.hide() else password.reveal() }
    }
    if (shown) when (val result = password.result) {
        is PasswordDisplayResult.Saved -> DialogRow("密码", result.value)
        PasswordDisplayResult.NotSaved -> DialogDesc("密码未保存，请重新登录保存", 0.dp)
        PasswordDisplayResult.NoPassword -> DialogDesc("此身份没有账号密码", 0.dp)
        PasswordDisplayResult.Unavailable -> ErrText("身份已变化或安全存储不可用，请重试")
        null -> DialogDesc("正在读取…", 0.dp)
    }
}
