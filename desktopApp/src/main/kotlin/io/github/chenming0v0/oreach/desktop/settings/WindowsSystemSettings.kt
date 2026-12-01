// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.settings

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.desktop.DesktopArguments
import io.github.chenming0v0.oreach.desktop.LaunchMode
import io.github.chenming0v0.oreach.ui.desktop.DesktopSettingValue
import io.github.chenming0v0.oreach.ui.desktop.DesktopSystemSetting
import io.github.chenming0v0.oreach.ui.desktop.DesktopSystemSettingsPort
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal const val PREVENT_SLEEP_KEY = "desktop.system-settings.prevent-sleep.v1"

internal class WindowsSystemSettings(
    private val startup: WindowsAutoStart,
    private val power: PowerRequestLease,
    private val secrets: SecretStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DesktopSystemSettingsPort, AutoCloseable {
    private val lock = Any()
    private var closed = false
    private var desiredSleepPrevention: Boolean? = null
    val hasPendingHandle: Boolean get() = synchronized(lock) { power.hasHandle }

    private fun loadPreference(): Boolean {
        desiredSleepPrevention?.let { return it }
        val saved = when (secrets.read(PREVENT_SLEEP_KEY)) {
            null, "false" -> false
            "true" -> true
            else -> error("防休眠偏好无法读取，请检查设置存储")
        }
        desiredSleepPrevention = saved
        return saved
    }

    private fun powerValue(error: String? = null): DesktopSettingValue = DesktopSettingValue(
        enabled = power.active, error = error,
        detail = when {
            desiredSleepPrevention == null -> "尚未确认已保存的防休眠选择"
            desiredSleepPrevention == true && !power.active -> "已保存开启，本次请求尚未生效；刷新重试，下次启动也会重新申请"
            desiredSleepPrevention == false && power.active -> "本次请求仍在生效，已保存关闭；请重试关闭"
            else -> "应用运行时申请阻止空闲休眠；手动休眠及 Windows 电池策略优先"
        },
    )

    private fun setPower(enabled: Boolean): DesktopSettingValue {
        loadPreference()
        val previous = power.active
        power.setRequired(enabled)
        try {
            secrets.write(PREVENT_SLEEP_KEY, enabled.toString())
        } catch (error: Exception) {
            try { power.setRequired(previous) } catch (rollback: Throwable) { error.addSuppressed(rollback) }
            return powerValue("保存防休眠选择失败：${message(error)}")
        }
        desiredSleepPrevention = enabled
        return powerValue()
    }

    override suspend fun read(setting: DesktopSystemSetting): DesktopSettingValue = access(setting) {
        when (setting) {
            DesktopSystemSetting.AutoStart -> startup.read()
            DesktopSystemSetting.PreventSleep -> { power.setRequired(loadPreference()); powerValue() }
        }
    }
    override suspend fun set(setting: DesktopSystemSetting, enabled: Boolean): DesktopSettingValue = access(setting) {
        when (setting) {
            DesktopSystemSetting.AutoStart -> startup.set(enabled)
            DesktopSystemSetting.PreventSleep -> setPower(enabled)
        }
    }

    private suspend fun access(setting: DesktopSystemSetting, block: () -> DesktopSettingValue): DesktopSettingValue =
        // 已经开始的平台操作必须完成或回滚，窗口关闭与 IO 操作共用同一把锁。
        withContext(NonCancellable + dispatcher) {
            synchronized(lock) {
                if (closed) return@synchronized DesktopSettingValue.unavailable("窗口设置已关闭")
                try {
                    block()
                } catch (error: Exception) {
                    failure(setting, error)
                } catch (error: LinkageError) {
                    failure(setting, error)
                }
            }
        }

    private fun failure(setting: DesktopSystemSetting, error: Throwable): DesktopSettingValue = when (setting) {
        DesktopSystemSetting.AutoStart -> DesktopSettingValue(error = "自启动操作失败：${message(error)}")
        DesktopSystemSetting.PreventSleep -> powerValue("防休眠操作失败：${message(error)}")
    }

    override fun close() = synchronized(lock) {
        closed = true
        // 退出不改写持久选择；失败时句柄仍属于本对象，finally / shutdown hook 可重试。
        power.close()
    }

    private fun message(error: Throwable): String = (listOf(error) + error.suppressed.toList())
        .joinToString("；") { it.message ?: it.javaClass.simpleName }
}

internal fun createWindowsSystemSettings(args: DesktopArguments, secrets: SecretStore): WindowsSystemSettings? {
    // 所有诊断、UI smoke 和非 Windows 环境都保持默认不可用。
    if (args.mode != LaunchMode.NORMAL || !System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return null
    val command = runCatching { packagedStartupCommand(ProcessHandle.current().info().command().orElse(null), args.dataDirectory) }.getOrNull()
    return WindowsSystemSettings(WindowsAutoStart(command, RegistryStartupEntry()),
        PowerRequestLease(WindowsPowerRequestApi()), secrets)
}
