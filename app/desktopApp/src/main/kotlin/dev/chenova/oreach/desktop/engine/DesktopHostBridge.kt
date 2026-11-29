// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop.engine

import dev.chenova.oreach.engine.HostBridge
import dev.chenova.oreach.engine.HostRuntimeState
import dev.chenova.oreach.engine.PendingPairing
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

/** 宿主核心管家桥：直接调用 UniFFI 生成绑定。 */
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
            val dir = locateHostCoreDir() ?: error("未找到内置宿主核心（resources/host-core）")
            target.startSunshine(dir.toString(), 47989u)
            _state.value = HostRuntimeState(
                enabled = true,
                status = "宿主核心已启动",
                pendingPairings = _state.value.pendingPairings,
            )
            startPolling(target)
        } else {
            stopPolling()
            target.stopSunshine()
            _state.value = HostRuntimeState(enabled = false, status = "已停止")
        }
    }

    override suspend fun pendingPairings(): Result<List<PendingPairing>> = runCatching {
        val target = engine ?: error("引擎未加载")
        target.pendingPairings().map { PendingPairing(it.id, it.name, it.address) }
    }

    override suspend fun approve(pairingId: String, pin: String): Result<Unit> = runCatching {
        val target = engine ?: error("引擎未加载")
        if (!target.approvePairing(pairingId, pin)) {
            error("配对码错误或请求已失效")
        }
        _state.value = _state.value.copy(
            status = "配对已批准",
            pendingPairings = _state.value.pendingPairings.filterNot { it.id == pairingId },
        )
    }

    private fun startPolling(target: MofoEngine) {
        stopPolling()
        pollJob = scope.launch {
            while (true) {
                runCatching {
                    target.pendingPairings().map { PendingPairing(it.id, it.name, it.address) }
                }.onSuccess { pending ->
                    _state.value = _state.value.copy(pendingPairings = pending)
                }
                delay(2000)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun locateHostCoreDir(): Path? {
        System.getenv("MOFO_HOST_CORE_DIR")?.let { return Path.of(it) }
        System.getProperty("compose.application.resources.dir")?.let {
            val dir = Path.of(it, "host-core")
            if (Files.isDirectory(dir)) return dir
        }
        val dev = Path.of("app", "desktopApp", "resources", "common", "host-core")
        return if (Files.isDirectory(dev)) dev.toAbsolutePath() else null
    }

}
