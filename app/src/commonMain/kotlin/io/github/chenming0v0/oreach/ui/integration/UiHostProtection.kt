// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.MediaRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val HOST_PROTECTION_KEY = "host-configuration-protection"
internal const val HOST_PROTECTION_MESSAGE = "本机正在被远控，请断开连接后修改配置"

data class HostProtectionState(
    val enabled: Boolean = true,
    val loaded: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
)

/** 本机偏好随运行时保留；重新打开 Android 界面不会解除正在进行的保护。 */
internal class UiHostProtection(private val secrets: SecretStore, private val isHost: () -> Boolean) {
    private val mutable = MutableStateFlow(HostProtectionState())
    val state = mutable.asStateFlow()
    private val gate = Mutex()
    val active: Boolean get() = mutable.value.enabled && isHost()

    suspend fun load() = gate.withLock { loadLocked() }

    private suspend fun loadLocked() {
        if (mutable.value.loaded) return
        try {
            val enabled = withContext(Dispatchers.Default) { secrets.read(HOST_PROTECTION_KEY)?.toBooleanStrictOrNull() ?: true }
            mutable.value = HostProtectionState(enabled = enabled, loaded = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = HostProtectionState(loaded = true, error = "读取保护设置失败，已默认开启保护")
        }
    }

    suspend fun setEnabled(enabled: Boolean): UiResult = gate.withLock {
        loadLocked()
        if (active) return@withLock UiResult.Unavailable(HOST_PROTECTION_MESSAGE, "host_protected")
        mutable.value = mutable.value.copy(saving = true, error = null)
        try {
            withContext(Dispatchers.Default) { secrets.write(HOST_PROTECTION_KEY, enabled.toString()) }
            mutable.value = mutable.value.copy(enabled = enabled)
            UiResult.Completed(if (enabled) "被控时保护应用配置已开启" else "被控时保护应用配置已关闭")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val message = "保护设置保存失败，请重试"
            mutable.value = mutable.value.copy(error = message)
            UiResult.Unavailable(message)
        } finally {
            mutable.value = mutable.value.copy(saving = false)
        }
    }
}

/** 授权从开始建立到原生资源真正释放期间均受保护，停止失败不能提前解锁。 */
val UiSnapshot.hostProtected: Boolean
    get() = hostProtection.enabled && media.authorization?.role == MediaRole.Host

internal fun UiAction.allowedDuringHostProtection(): Boolean = this == UiAction.Stop || this is UiAction.Window
