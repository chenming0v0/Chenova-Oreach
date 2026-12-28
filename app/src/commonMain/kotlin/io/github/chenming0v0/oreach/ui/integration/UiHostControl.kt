// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

interface UiHostControl {
    val state: StateFlow<UiHostControlState>
    fun select(id: String)
    fun action(id: String)
    fun refresh()
    fun grantRecoveryPermission()
    fun setRecoveryEnabled(enabled: Boolean)
    fun openBackgroundSettings()
    fun setBackgroundEnabled(enabled: Boolean) {}
}

data class UiPrivilegeItem(val id: String, val title: String, val icon: String, val status: String,
    val detail: String, val action: String, val detected: Boolean = true, val ready: Boolean = false,
    val failed: Boolean = false)
data class UiHostControlState(
    val selected: String = "accessibility", val summary: String = "正在读取本机特权状态",
    val items: List<UiPrivilegeItem> = emptyList(), val recoveryEnabled: Boolean = false,
    val recoveryPermission: Boolean = false, val recoveryDetail: String = "自动恢复未开启", val busy: Boolean = false,
    val backgroundEnabled: Boolean = false, val backgroundRunning: Boolean = false,
    val backgroundBusy: Boolean = false, val backgroundDetail: String = "后台接收未开启；关闭界面后停止监听",
)
val LocalUiHostControl = staticCompositionLocalOf<UiHostControl?> { null }
