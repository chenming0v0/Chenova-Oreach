// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.host

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 回调只分派管理器操作，等待启动或停止在引擎后台完成。 */
@Composable
fun WindowsHostUi(
    state: HostPermissionState,
    onAllowInput: (Boolean) -> Unit,
    onAccept: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.background(Color(0xFFF5F6F8), RoundedCornerShape(16.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HostText("允许 ${state.peerName} 查看 ${state.displayName}")
        HostText("允许键鼠控制后，对方也能操作任务管理器等管理员窗口。锁屏或进入 UAC 安全桌面会结束共享。")
        HostText(if (state.audioEnabled) "当前使用 H.264 和立体声，分辨率默认跟随被控端，帧率以本次连接协商结果为准。" else "当前使用 H.264，分辨率默认跟随被控端，帧率以本次连接协商结果为准，声音关闭。")
        Row(
            Modifier.sizeIn(minHeight = 48.dp).toggleable(
                value = state.allowInput, enabled = state.canAccept,
                role = Role.Checkbox, onValueChange = onAllowInput,
            ).padding(12.dp),
        ) {
            HostText(if (state.allowInput) "☑ 允许鼠标和键盘控制" else "☐ 允许鼠标和键盘控制")
        }
        HostText(when (state.phase) {
            HostPermissionState.Phase.AwaitingConsent -> "等待你的授权"
            HostPermissionState.Phase.Preparing -> "正在准备屏幕共享"
            HostPermissionState.Phase.Ready -> "屏幕已就绪，等待对方连接"
            HostPermissionState.Phase.Pairing -> "正在验证媒体证书"
            HostPermissionState.Phase.Active -> "对方正在连接本机屏幕"
            HostPermissionState.Phase.Stopping -> "正在停止共享并释放输入"
            HostPermissionState.Phase.Closed -> "屏幕共享已结束"
            HostPermissionState.Phase.Failed -> "屏幕共享失败"
        })
        state.failure?.let { HostText(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.canAccept) HostAction("允许本次共享", onAccept)
            if (state.canStop) HostAction("立即停止共享", onStop)
        }
    }
}

@Composable
private fun HostText(value: String) {
    BasicText(value, style = TextStyle(color = Color(0xFF192333), fontSize = 15.sp, lineHeight = 22.sp))
}

@Composable
private fun HostAction(label: String, onClick: () -> Unit) {
    BasicText(
        label,
        modifier = Modifier.background(Color(0xFF125DAD), RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick).sizeIn(minHeight = 48.dp)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        style = TextStyle(color = Color.White, fontSize = 15.sp),
    )
}
