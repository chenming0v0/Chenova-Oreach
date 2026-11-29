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

/** Moonlight 应用列表项。 */
data class RemoteApp(val id: String, val title: String)

sealed interface StreamState {
    data object Idle : StreamState
    data class Preparing(val message: String) : StreamState
    data class Streaming(val host: String) : StreamState
    data class Failed(val message: String) : StreamState
}

/**
 * Moonlight 串流控制接口（桌面端由 UniFFI 绑定实现，Android 端为占位）。
 */
interface StreamingBridge {
    val isAvailable: Boolean
    val frames: StateFlow<VideoFrame?>
    val state: StateFlow<StreamState>

    /** 与对端 Sunshine 配对（PIN 由宿主机展示）。 */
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

/** Sunshine 被控端状态。 */
data class HostRuntimeState(
    val enabled: Boolean = false,
    val status: String = "未启动",
    val pin: String? = null,
)

/**
 * Sunshine 宿主管家接口（桌面端实现；Android 端占位）。
 */
interface HostBridge {
    val isAvailable: Boolean
    val state: StateFlow<HostRuntimeState>

    suspend fun setEnabled(enabled: Boolean): Result<Unit>

    /** 批准客户端配对（API 或手动确认）。 */
    suspend fun approve(pin: String): Result<Unit>
}

class NoopHostBridge : HostBridge {
    override val isAvailable: Boolean = false
    private val _state = MutableStateFlow(HostRuntimeState(status = "宿主管家未接入"))
    override val state: StateFlow<HostRuntimeState> = _state.asStateFlow()

    override suspend fun setEnabled(enabled: Boolean): Result<Unit> =
        Result.failure(UnsupportedOperationException("宿主管家未接入"))

    override suspend fun approve(pin: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("宿主管家未接入"))
}
