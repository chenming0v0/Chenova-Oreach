// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class DesktopSystemSetting { AutoStart, PreventSleep }

/** enabled 仅表示平台确认的实际状态；null 表示尚无法确认。 */
data class DesktopSettingValue(
    val enabled: Boolean? = null,
    val unavailableReason: String? = null,
    val error: String? = null,
    val detail: String? = null,
) {
    companion object {
        fun unavailable(reason: String) = DesktopSettingValue(unavailableReason = reason)
    }
}

data class DesktopSettingState(
    val value: DesktopSettingValue = DesktopSettingValue.unavailable("尚未读取系统设置"),
    val busy: Boolean = false,
)

/** 平台拥有系统资源；页面读取、设置和销毁不会转移其所有权。 */
interface DesktopSystemSettingsPort {
    suspend fun read(setting: DesktopSystemSetting): DesktopSettingValue
    suspend fun set(setting: DesktopSystemSetting, enabled: Boolean): DesktopSettingValue

    object Unavailable : DesktopSystemSettingsPort {
        override suspend fun read(setting: DesktopSystemSetting) =
            DesktopSettingValue.unavailable("当前运行环境不支持此系统设置")
        override suspend fun set(setting: DesktopSystemSetting, enabled: Boolean) = read(setting)
    }
}

class DesktopSystemSettingsState(
    private val scope: CoroutineScope?,
    private val port: DesktopSystemSettingsPort = DesktopSystemSettingsPort.Unavailable,
) {
    var autoStart by mutableStateOf(DesktopSettingState())
        private set
    var preventSleep by mutableStateOf(DesktopSettingState())
        private set

    operator fun get(setting: DesktopSystemSetting) = when (setting) {
        DesktopSystemSetting.AutoStart -> autoStart
        DesktopSystemSetting.PreventSleep -> preventSleep
    }

    private fun update(setting: DesktopSystemSetting, value: DesktopSettingState) {
        when (setting) {
            DesktopSystemSetting.AutoStart -> autoStart = value
            DesktopSystemSetting.PreventSleep -> preventSleep = value
        }
    }

    fun refreshAll() { DesktopSystemSetting.entries.forEach { refresh(it) } }
    fun refresh(setting: DesktopSystemSetting): Job? = request(setting) { port.read(setting) }

    fun set(setting: DesktopSystemSetting, enabled: Boolean): Job? {
        val current = get(setting)
        if (current.busy || current.value.unavailableReason != null || current.value.enabled == null) return null
        return request(setting) { port.set(setting, enabled) }
    }

    private fun request(setting: DesktopSystemSetting, operation: suspend () -> DesktopSettingValue): Job? {
        if (get(setting).busy) return null
        val activeScope = scope ?: run {
            update(setting, DesktopSettingState(DesktopSettingValue.unavailable("当前页面未连接平台设置")))
            return null
        }
        // 在调度协程前占用，避免连续点击提交重复请求；不提前改变开关值。
        update(setting, get(setting).copy(busy = true))
        return activeScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                coroutineContext.ensureActive()
                update(setting, DesktopSettingState(operation()))
            } catch (error: CancellationException) {
                update(setting, DesktopSettingState(DesktopSettingValue(error = "读取已中断，请刷新系统状态")))
                throw error
            } catch (error: Exception) {
                update(setting, DesktopSettingState(DesktopSettingValue(error = error.message ?: "系统设置操作失败，请重试")))
            } finally {
                update(setting, get(setting).copy(busy = false))
            }
        }
    }
}
