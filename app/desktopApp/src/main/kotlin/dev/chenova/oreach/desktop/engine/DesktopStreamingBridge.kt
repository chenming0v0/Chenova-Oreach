// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop.engine

import dev.chenova.oreach.engine.StreamState
import dev.chenova.oreach.engine.StreamingBridge
import dev.chenova.oreach.engine.VideoFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import uniffi.mofo_engine.EngineConfig
import uniffi.mofo_engine.FrameSink
import uniffi.mofo_engine.MofoEngine

/**
 * 桌面端 Moonlight 串流桥：持有 UniFFI 引擎对象并把帧/事件转成 Compose 状态。
 */
class DesktopStreamingBridge : StreamingBridge {
    override val isAvailable: Boolean = EngineLoader.isEngineAvailable()

    private val engine: MofoEngine? = if (isAvailable) {
        runCatching {
            MofoEngine().apply {
                init(
                    EngineConfig(
                        deviceName = "MoFo Desktop",
                        backendUrl = null,
                        tailscaleAuthKey = null,
                        keyPath = null,
                        serverCertFingerprint = null,
                    ),
                )
            }
        }.getOrNull()
    } else {
        null
    }

    private val _frames = MutableStateFlow<VideoFrame?>(null)
    override val frames: StateFlow<VideoFrame?> = _frames.asStateFlow()

    private val _state = MutableStateFlow<StreamState>(StreamState.Idle)
    override val state: StateFlow<StreamState> = _state.asStateFlow()

    private var sessionId: String? = null

    private val sink = object : FrameSink {
        override fun onFrame(width: UInt, height: UInt, rgba: ByteArray) {
            _frames.value = VideoFrame(width.toInt(), height.toInt(), rgba)
        }

        override fun onStreamEvent(kind: String, message: String) {
            when (kind) {
                "connected" -> _state.value = StreamState.Streaming(message.ifBlank { "已连接" })
                "terminated" -> _state.value = StreamState.Failed(message.ifBlank { "串流已结束" })
                "failed", "decode-error" -> _state.value = StreamState.Failed(message.ifBlank { kind })
                else -> Unit
            }
        }
    }

    override suspend fun pair(host: String, pin: String): Result<Unit> = runCatchingEngine {
        withContext(Dispatchers.IO) {
            engine?.pair(host, pin) ?: error("引擎未加载")
            Unit
        }
    }

    override suspend fun start(
        host: String,
        appId: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
    ): Result<Unit> = runCatchingEngine {
        _state.value = StreamState.Preparing("正在启动串流…")
        val id = withContext(Dispatchers.IO) {
            engine?.startStream(
                host = host,
                appId = appId,
                width = width.toUInt(),
                height = height.toUInt(),
                fps = fps.toUInt(),
                bitrateKbps = bitrateKbps.toUInt(),
                sink = sink,
            ) ?: error("引擎未加载")
        }
        sessionId = id
        _state.value = StreamState.Streaming(host)
    }

    override fun stop() {
        val id = sessionId ?: return
        sessionId = null
        runCatching { engine?.stopStream(id) }
        _state.value = StreamState.Idle
        _frames.value = null
    }

    override fun mousePosition(x: Int, y: Int, refWidth: Int, refHeight: Int) {
        runCatching {
            engine?.sendMousePosition(
                x.coerceIn(0, Short.MAX_VALUE.toInt()).toShort(),
                y.coerceIn(0, Short.MAX_VALUE.toInt()).toShort(),
                refWidth.coerceIn(1, Short.MAX_VALUE.toInt()).toShort(),
                refHeight.coerceIn(1, Short.MAX_VALUE.toInt()).toShort(),
            )
        }
    }

    override fun mouseButton(button: Int, pressed: Boolean) {
        runCatching { engine?.sendMouseButton(button, pressed) }
    }

    override fun key(vk: Int, pressed: Boolean) {
        runCatching { engine?.sendKey(vk, pressed) }
    }

    override fun scroll(delta: Int) {
        runCatching { engine?.sendScroll(delta) }
    }

    private inline fun <T> runCatchingEngine(block: () -> T): Result<T> =
        runCatching { block() }.recoverCatching { throwable ->
            _state.value = StreamState.Failed(throwable.message ?: "引擎调用失败")
            throw throwable
        }
}
