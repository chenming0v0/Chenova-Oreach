// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import java.awt.Canvas
import java.awt.EventQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** stopAndAwaitClosed 必须等到 sink join 和 pin release；不能只等 media.stop 的 accepted。 */
class DesktopMediaLifecycle(
    private val registry: DesktopMediaRegistry,
    private val stopAndAwaitClosed: suspend () -> Unit,
    private val onSurfaceReady: (Long) -> Unit,
    private val onFailure: (Throwable) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closeMutex = Mutex()
    @Volatile var surfaceId: Long? = null
        private set
    @Volatile private var closing = false
    /** stop 成功后再次 close（窗口关闭与共享UI卸载可能各调一次）必须是无副作用的空操作。 */
    @Volatile private var stopped = false
    private var removal: (() -> Unit)? = null
    var input: DesktopInputMapper? = null
        private set

    fun attach(canvas: Canvas, mapper: DesktopInputMapper?) {
        check(EventQueue.isDispatchThread())
        check(!closing && surfaceId == null)
        input = mapper
        surfaceId = registry.register(canvas)
        onSurfaceReady(requireNotNull(surfaceId))
    }

    /** media.start分配真实ID后才绑定输入，登记Canvas时不使用占位ID。 */
    fun activateInput(mapper: DesktopInputMapper) {
        check(EventQueue.isDispatchThread() && !closing && surfaceId != null && input == null)
        input = mapper
        mapper.attach()
    }

    /** 输入关闭先排空并ReleaseAll，之后才可用同一Surface重新安装输入映射。 */
    suspend fun deactivateInput() {
        val mapper = withContext(Dispatchers.Swing) { input?.also { it.stopAccepting() } } ?: return
        mapper.drainAndRelease()
        withContext(Dispatchers.Swing) { mapper.closeAfterStop(); if (input === mapper) input = null }
    }

    /** 共享 UI 在移除 SwingPanel、销毁 Window 或更换 Canvas 前调用并等待。 */
    suspend fun close() = closeMutex.withLock {
        closing = true
        val id = surfaceId
        if (id == null) {
            if (!stopped) { stopAndAwaitClosed(); stopped = true }
            return@withLock
        }
        withContext(Dispatchers.Swing) { input?.stopAccepting() }
        val inputFailure = runCatching { input?.drainAndRelease() }.exceptionOrNull()
        withContext(Dispatchers.IO) {
            if (!stopped) { stopAndAwaitClosed(); stopped = true }
            registry.unregister(id)
        }
        withContext(Dispatchers.Swing) {
            surfaceId = null
            input?.closeAfterStop()
            input = null
            removal?.invoke()
            removal = null
            inputFailure?.let(onFailure)
        }
    }

    internal fun reportFailure(failure: Throwable) { onFailure(failure) }

    internal fun requestRemoval(action: () -> Unit) {
        check(EventQueue.isDispatchThread())
        if (surfaceId == null) { action(); return }
        removal = action
        scope.launch {
            try { close() } catch (failure: Throwable) { withContext(Dispatchers.Swing) { onFailure(failure) } }
        }
    }

    /** 回收失败保留 HWND 与注销状态，用户重试停止时继续完成同一次回收。 */
    fun retryClose() {
        scope.launch { try { close() } catch (failure: Throwable) { withContext(Dispatchers.Swing) { onFailure(failure) } } }
    }
}
