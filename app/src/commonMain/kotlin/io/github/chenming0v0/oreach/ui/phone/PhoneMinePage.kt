// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun PhoneMinePage(state: PhoneUiState, onGuide: (() -> Unit)? = null, onScan: (() -> Unit)? = null) {
    val c = OreachTheme.colors
    val shown = state.shownIdentity()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 28.dp)) {
            Pressable(
                Modifier.fillMaxWidth().guide(GuideTargetIds.ME_HEAD).prototypeEnter(0),
                scale = 1f,
                onClick = {
                    state.push(if (shown != null) PhoneModal.Account() else PhoneModal.LoginPick())
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CatAvatar(
                        74.dp,
                        when (shown?.kind) {
                            SourceKind.Official -> c.srcOfficial
                            SourceKind.Server -> c.srcServer
                            SourceKind.Tailscale -> c.srcTs
                            else -> null
                        },
                    )
                    Column(Modifier.weight(1f)) {
                        PText(
                            shown?.name ?: "未登录",
                            PhoneType.pageName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (shown != null) {
                            Spacer(Modifier.height(8.dp))
                            PhoneTag(shown.label, sourceColor(shown.kind, c))
                        } else {
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PText("点击登录", PhoneType.label, c.onSurface2)
                                PhoneIcon("chev-r", 14.dp, c.onSurface2, 2f)
                            }
                        }
                    }
                }
            }
            Box(Modifier.align(Alignment.TopEnd).padding(top = 4.dp).guide(GuideTargetIds.ME_SCAN)) {
                PhoneIconButton("scan", size = 40.dp, iconSize = 26.dp, tint = c.onSurface) {
                    onScan?.invoke() ?: state.openScan()
                }
            }
        }

        if (state.top() == null) PhonePasswordRow(state)
        PhoneCard(Modifier.prototypeEnter(1)) {
            val items = listOf(
                Triple("file", "已接收文件", "stub"),
                Triple("mail", "消息中心", "stub"),
                Triple("help", "帮助与反馈", "stub"),
                Triple("hand", "新手引导", "guide"),
                Triple("code", "开源与许可", "licenses"),
                Triple("gear", "设置", "settings"),
            )
            items.forEachIndexed { index, item ->
                if (index > 0) RowDivider()
                PhoneRow(
                    title = item.second,
                    icon = item.first,
                    iconTint = c.onSurface,
                    modifier = if (item.third == "guide") Modifier.guide(GuideTargetIds.ME_GUIDE) else Modifier,
                    onClick = {
                        when (item.third) {
                            "guide" -> onGuide?.invoke() ?: state.toast("当前页面未提供引导入口")
                            "licenses" -> state.push(PhoneModal.Licenses())
                            "settings" -> state.push(PhoneModal.Settings())
                            else -> state.toast("「${item.second}」在原型里没有展开")
                        }
                    },
                ) {
                    ChevronRight()
                }
            }
        }
        Footnote("辰夕易达 · 永久免费，永久开源（AGPL-3.0）", Modifier.fillMaxWidth(), center = true)
    }
}
