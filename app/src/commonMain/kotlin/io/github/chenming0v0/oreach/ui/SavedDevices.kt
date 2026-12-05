// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.DeviceLibraryState
import io.github.chenming0v0.oreach.domain.SavedDevice
import top.yukonga.miuix.kmp.overlay.OverlayDialog

@Composable
internal fun SavedDevices(state: DeviceLibraryState, onTarget: (SavedDevice) -> Unit) {
    var list by remember { mutableStateOf<String?>(null) }
    Section("快捷访问") {
        Action("最近连接") { list = "最近连接" }
        Action("收藏设备") { list = "收藏设备" }
    }
    OverlayDialog(show = list != null, title = list, onDismissRequest = { list = null }) {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val items = state.devices.filter { if (list == "收藏设备") it.favorite else it.lastConnectedAt != null }
            if (items.isEmpty()) Hint(if (list == "收藏设备") "还没有收藏设备，可在设备详情中收藏。" else "还没有成功连接记录。")
            items.forEach { device -> Action("${device.name} · ${device.profileId?.let { "服务器 $it" } ?: "手动邀请"}") { onTarget(device); list = null } }
            Hint("选择后使用该设备记录已记住的身份核验；重新连接需要伙伴提供新的有效邀请。")
            Action("关闭") { list = null }
        }
    }
}
