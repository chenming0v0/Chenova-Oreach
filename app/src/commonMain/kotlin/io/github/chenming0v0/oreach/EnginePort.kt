// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach

/** 平台负责后台调用原生引擎、传播真实异常及应用级资源释放。 */
interface EnginePort {
    val tailscaleConfigured: Boolean get() = false
    val connectivityRestored: kotlinx.coroutines.flow.Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()
    suspend fun request(operation: String, payload: String = "{}"): String
    fun shutdown()
}

/** 平台提供加密存储；共享层只保存配置、偏好与令牌。 */
interface SecretStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}
