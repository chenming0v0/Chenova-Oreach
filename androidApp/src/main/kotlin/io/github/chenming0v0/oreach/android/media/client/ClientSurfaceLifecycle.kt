// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.view.Surface
import io.github.chenming0v0.oreach.media.client.NativeBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 由 Application/SessionController 实现；对象与 scope 必须跨 Activity 重建存活。 */
interface ClientSurfaceSession {
    fun registerSurface(surface: Surface): Long
    /** 调用统一 registry；false 表示 busy，ID 已失效但 pin 尚未回收。 */
    fun unregisterSurface(id: Long): Boolean
    /** 立即发取消，不能排在阻塞的 start 后面。 */
    fun interruptForSurfaceLoss(id: Long)
    /** 等待 client_stop、sink cleanup、pin 释放及 Closed，失败必须抛异常并保留回收状态。 */
    suspend fun stopAndAwaitClosed(id: Long)
    /** 使用当前应用级授权/offer 恢复连接；禁止复用旧 media_id/SurfaceId。 */
    suspend fun connectSurface(id: Long)
    fun surfaceFailure(error: Throwable)
}

class ClientSurfaceLifecycle(private val session: ClientSurfaceSession, private val applicationScope: CoroutineScope) {
    private data class Binding(val id: Long, val surface: Surface, var unregistered: Boolean = false)
    private val queue = Mutex()
    private var current: Binding? = null
    private val retired = ArrayDeque<Binding>()
    private var revision = 0L

    init { NativeBridge.initialize() }
    /** SurfaceHolder.Callback 在主线程调用这些方法。 */
    fun created(surface: Surface) {
        check(current == null)
        val binding = try { Binding(session.registerSurface(surface), surface) }
        catch (error: Exception) { session.surfaceFailure(error); return }
        require(binding.id != 0L)
        current = binding; val version = ++revision
        applicationScope.launch(Dispatchers.Main.immediate) {
            try {
                queue.withLock {
                    drainRetired()
                    if (version == revision && current === binding && binding.surface.isValid) {
                        withContext(Dispatchers.IO) { session.connectSurface(binding.id) }
                    }
                }
            } catch (error: Exception) { session.surfaceFailure(error) }
        }
    }
    fun destroyed() {
        val binding = current ?: return
        current = null; revision++
        // 同步禁止旧 Surface 新输出；native 内屏障只等待当前短同步调用。
        NativeBridge.detachSurface(binding.surface)
        retired.addLast(binding)
        try {
            session.interruptForSurfaceLoss(binding.id)
            binding.unregistered = session.unregisterSurface(binding.id)
        } catch (error: Exception) { session.surfaceFailure(error) }
        applicationScope.launch(Dispatchers.Main.immediate) {
            try { queue.withLock { drainRetired() } }
            catch (error: Exception) { session.surfaceFailure(error) }
        }
    }
    /** 失败后由应用显式重试，不提前丢弃 registry ID。 */
    suspend fun retryCleanup() = withContext(Dispatchers.Main.immediate) { queue.withLock { drainRetired() } }
    private suspend fun drainRetired() {
        while (retired.isNotEmpty()) {
            val binding = retired.first()
            withContext(Dispatchers.IO) { session.stopAndAwaitClosed(binding.id) }
            if (!binding.unregistered) check(session.unregisterSurface(binding.id)) { "会话 Closed 后 Surface pin 仍未释放" }
            retired.removeFirst()
        }
    }
}
