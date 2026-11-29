// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 一帧 RGBA8 画面。 */
class VideoFrame(
    val width: Int,
    val height: Int,
    val rgba: ByteArray,
)

/** 串流应用列表项。 */
data class RemoteApp(val id: String, val title: String)

sealed interface StreamState {
    data object Idle : StreamState
    data class Preparing(val message: String) : StreamState
    data class Streaming(val host: String) : StreamState
    data class Failed(val message: String) : StreamState
}

/**
 * 串流控制接口（桌面端由 UniFFI 绑定实现，Android 端为占位）。
 */
interface StreamingBridge {
    val isAvailable: Boolean
    val frames: StateFlow<VideoFrame?>
    val state: StateFlow<StreamState>

    /** 与对端宿主核心配对（PIN 由被控端展示）。 */
    suspend fun pair(host: String, pin: String): Result<Unit>

    /** 拉取应用列表并启动串流。 */
    suspend fun start(
        host: String,
        appId: String = "",
        width: Int = 1280,
        height: Int = 720,
        fps: Int = 30,
        bitrateKbps: Int = 6000,
    ): Result<Unit>

    fun stop()

    fun mousePosition(x: Int, y: Int, refWidth: Int, refHeight: Int)
    fun mouseButton(button: Int, pressed: Boolean)
    fun key(vk: Int, pressed: Boolean)
    fun scroll(delta: Int)
}

/** 未接入引擎时的占位实现。 */
class NoopStreamingBridge : StreamingBridge {
    override val isAvailable: Boolean = false
    private val _frames = MutableStateFlow<VideoFrame?>(null)
    override val frames: StateFlow<VideoFrame?> = _frames.asStateFlow()
    private val _state = MutableStateFlow<StreamState>(StreamState.Idle)
    override val state: StateFlow<StreamState> = _state.asStateFlow()

    override suspend fun pair(host: String, pin: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("串流引擎未接入"))

    override suspend fun start(
        host: String,
        appId: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("串流引擎未接入"))

    override fun stop() = Unit
    override fun mousePosition(x: Int, y: Int, refWidth: Int, refHeight: Int) = Unit
    override fun mouseButton(button: Int, pressed: Boolean) = Unit
    override fun key(vk: Int, pressed: Boolean) = Unit
    override fun scroll(delta: Int) = Unit
}

/** 宿主核心状态。 */
data class HostRuntimeState(
    val enabled: Boolean = false,
    val status: String = "未启动",
    val pendingPairings: List<PendingPairing> = emptyList(),
)

/** 等待宿主批准的客户端配对请求。 */
data class PendingPairing(
    val id: String,
    val name: String,
    val address: String,
)

/**
 * 宿主核心管家接口（桌面端实现；Android 端占位）。
 */
interface HostBridge {
    val isAvailable: Boolean
    val state: StateFlow<HostRuntimeState>

    suspend fun setEnabled(enabled: Boolean): Result<Unit>

    /** 查询等待批准的客户端配对请求。 */
    suspend fun pendingPairings(): Result<List<PendingPairing>>

    /** 用客户端展示的 4 位配对码批准指定请求。 */
    suspend fun approve(pairingId: String, pin: String): Result<Unit>
}

class NoopHostBridge : HostBridge {
    override val isAvailable: Boolean = false
    private val _state = MutableStateFlow(HostRuntimeState(status = "宿主管家未接入"))
    override val state: StateFlow<HostRuntimeState> = _state.asStateFlow()

    override suspend fun setEnabled(enabled: Boolean): Result<Unit> =
        Result.failure(UnsupportedOperationException("宿主管家未接入"))

    override suspend fun pendingPairings(): Result<List<PendingPairing>> =
        Result.success(emptyList())

    override suspend fun approve(pairingId: String, pin: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("宿主管家未接入"))
}
