// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.CancellationException

/** 平台只委托共享controller；同一个owner保存初次启动及当前流状态。 */
internal class WindowsCurrentStreamConfiguration(
    owner: StreamConfigurationOwner,
    private val transport: CurrentStreamTransport,
    enabled: Boolean = false,
    onDisplayChanged: suspend (MediaTarget, SessionDisplay) -> Unit = { _, _ -> },
) {
    constructor(owner: StreamConfigurationOwner, backend: SharedMediaBackend, enabled: Boolean = false,
        onDisplayChanged: suspend (MediaTarget, SessionDisplay) -> Unit = { _, _ -> }) : this(owner,
        object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = backend.request(operation, payload)
        }, enabled, onDisplayChanged)

    private val controller = CurrentStreamConfigurationController(owner, transport, enabled = enabled, onDisplayChanged = onDisplayChanged)
    val port: StreamConfigurationPort = object : StreamConfigurationPort by controller {
        override suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult =
            if (owner.streamConfiguration.value.attempt?.target != target) owner.changeCurrent(target, value)
            else controller.changeCurrent(target, value)
    }

    /** 初次真实呈现之后读取engine代次；旧运行时不提供v2时保留controller的Unsupported。 */
    suspend fun attach(stream: WindowsStreamConfiguration, target: MediaTarget): Boolean = try {
        val raw = transport.request(CurrentStreamRequests.statusOperation, stream.currentStatusRequest(target))
        val status = CurrentStreamStatus.parse(raw)
        val key = requireNotNull(controller.streamConfiguration.value.attempt)
        stream.attachCurrent(target, status, controller.supportsLiveBitrate(key, target)).also { if (it) controller.loadDisplays(target) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
