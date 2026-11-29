// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop.engine

import dev.chenova.oreach.engine.HostBridge
import dev.chenova.oreach.engine.HostRuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uniffi.mofo_engine.EngineConfig
import uniffi.mofo_engine.MofoEngine
import java.nio.file.Files
import java.nio.file.Path

/**
 * Sunshine 宿主管家桥。
 *
 * 宿主机 FFI（startSunshine / pendingPairing / approvePairing）由引擎侧补充，
 * 这里通过反射调用，绑定更新后无需改动 UI 层；旧绑定上会以「宿主管家不可用」降级。
 */
class DesktopHostBridge : HostBridge {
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    private val _state = MutableStateFlow(HostRuntimeState(status = "未启动"))
    override val state: StateFlow<HostRuntimeState> = _state.asStateFlow()

    override suspend fun setEnabled(enabled: Boolean): Result<Unit> = runCatching {
        val target = engine ?: error("引擎未加载")
        if (enabled) {
            val dir = locateSunshineDir() ?: error("未找到内置 Sunshine（resources/sunshine）")
            call(target, "startSunshine", arrayOf(dir.toString(), 47989))
            _state.value = HostRuntimeState(enabled = true, status = "Sunshine 已启动")
            startPolling(target)
        } else {
            stopPolling()
            call(target, "stopSunshine", emptyArray())
            _state.value = HostRuntimeState(enabled = false, status = "已停止")
        }
    }

    override suspend fun approve(pin: String): Result<Unit> = runCatching {
        val target = engine ?: error("引擎未加载")
        call(target, "approvePairing", arrayOf(pin, pin))
        _state.value = _state.value.copy(pin = null, status = "配对已批准")
    }

    private fun startPolling(target: MofoEngine) {
        stopPolling()
        pollJob = scope.launch {
            while (true) {
                val pin = runCatching { call(target, "pendingPairing", emptyArray()) as? String }.getOrNull()
                _state.value = _state.value.copy(pin = pin?.takeIf { it.isNotBlank() })
                delay(2000)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun locateSunshineDir(): Path? {
        System.getenv("MOFO_SUNSHINE_DIR")?.let { return Path.of(it) }
        System.getProperty("compose.application.resources.dir")?.let {
            val dir = Path.of(it, "sunshine")
            if (Files.isDirectory(dir)) return dir
        }
        val dev = Path.of("app", "desktopApp", "resources", "common", "sunshine")
        return if (Files.isDirectory(dev)) dev.toAbsolutePath() else null
    }

    /** 反射调用宿主机 FFI；绑定未包含该方法时抛 UnsupportedOperationException。 */
    private fun call(target: MofoEngine, name: String, args: Array<Any>): Any? {
        val method = target.javaClass.methods.firstOrNull { it.name == name }
            ?: throw UnsupportedOperationException("当前引擎构建不含 $name（宿主管家待更新 dll）")
        return method.invoke(target, *args)
    }
}
