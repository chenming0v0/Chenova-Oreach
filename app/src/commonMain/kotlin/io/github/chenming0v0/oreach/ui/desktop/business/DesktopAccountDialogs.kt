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
internal fun ColumnScope.AccountContent(model: DesktopModel, m: AccountModal) {
    val c = OreachTheme.colors
    val ids = model.identities()
    val shown = model.shownIdentity()
    DialogTitle("我的账号")
    DTxt("「我的」页默认按 官方服务器 > 自有服务器 > Tailscale 显示",
        modifier = Modifier.fillMaxWidth().padding(start = 36.dp, end = 36.dp, top = 4.dp, bottom = 10.dp),
        color = c.onSurface2, size = 13.5.sp, align = TextAlign.Center)
    DDialogBody {
        DTxt("已登录 ${ids.size}", modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
        Column(Modifier.fillMaxWidth().guide(GuideTargetIds.ACCOUNT_ROWS)) {
            ids.forEachIndexed { index, id ->
                val color = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).prototypeEnter(index, PrototypeEnter.DialogItem, id.key)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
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
                    if (shown?.key == id.key) DTag("显示中", c.primary)
                }
            }
        }
        DHoverBox(
            Modifier.fillMaxWidth().guide(GuideTargetIds.ACCOUNT_DISPLAY).padding(horizontal = 8.dp, vertical = 8.dp),
            shape = RoundedCornerShape(10.dp),
            onClick = { model.openModal(DisplayModal()) },
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                DTxt("在「我的」页显示", modifier = Modifier.weight(1f), size = 15.sp)
                DTxt(if (model.displayKey == null || shown == null) "自动" else shown.name, color = c.onSurface2, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp))
                DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
            }
        }
        ErrText(m.error)
        if (m.busy) DialogDesc("正在处理…", 0.dp)
    }
    BtnRow {
        DSecondaryButton("管理登录", Modifier.weight(1f)) {
            model.closeAllModals()
            model.view = DesktopView.Servers
        }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
        DTxt("退出全部登录", color = c.poor, size = 14.sp, modifier = Modifier.clickable(enabled = !m.busy) {
            model.submit(m, UiAction.LogoutAll) {
                if (model.identities().isEmpty()) {
                    model.dismiss(m)
                    model.showToast("已退出全部登录")
                } else m.error = "仍有账号未退出，请检查错误后重试"
            }
        })
    }
}
