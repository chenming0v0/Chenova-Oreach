// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 配置错误独立返回，不进入媒体控制失败后的 stop 路径。 */
class StreamConfigurationStore(private val port: StreamConfigurationPort?) {
    val state: StateFlow<StreamConfigurationState> = port?.streamConfiguration
        ?: MutableStateFlow(StreamConfigurationState()).asStateFlow()

    val inputBarrier: MediaInputBarrier? get() = port?.inputBarrier

    suspend fun saveNextStart(value: StreamPreference, deviceKey: String? = null): StreamChangeResult = call {
        if (deviceKey == null) it.saveNextStart(value) else it.saveDevicePreference(deviceKey, value)
    }
    suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult = call { it.changeCurrent(target, value) }
    suspend fun applyPreference(target: MediaTarget, value: StreamPreference): StreamChangeResult = call { it.applyPreference(target, value) }
    suspend fun changeWaitingBitrate(target: MediaTarget, value: StreamPreference): StreamChangeResult = call { it.changeWaitingBitrate(target, value) }
    suspend fun changeDisplay(target: MediaTarget, id: String): StreamChangeResult = call { it.changeDisplay(target, id) }

    private suspend fun call(action: suspend (StreamConfigurationPort) -> StreamChangeResult): StreamChangeResult {
        val platform = port ?: return StreamChangeResult.Unsupported("当前平台尚未接入流配置")
        return try { action(platform) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { StreamChangeResult.Failed("流配置操作失败，请重试") }
    }
}
