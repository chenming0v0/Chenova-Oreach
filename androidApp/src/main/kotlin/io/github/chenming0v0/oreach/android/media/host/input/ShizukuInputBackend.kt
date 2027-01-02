// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import io.github.chenming0v0.oreach.android.media.host.CaptureGeometry
import io.github.chenming0v0.oreach.android.media.host.DisplayInputGeometry
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 只有这个工作线程访问远端服务；几何屏障与输入共享同一顺序。 */
internal class ShizukuInputBackend(
    private val endpoint: ShizukuConnection.Endpoint,
    private val authorized: () -> Boolean,
    private val failure: (String) -> Unit,
    override val kind: HostInputKind = HostInputKind.SHIZUKU,
) : HostInputBackend {
    private val gate = Any()
    private val tasks = LinkedBlockingDeque<Runnable>(64)
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, tasks) { action ->
        Thread(action, "oreach-shizuku-bridge").apply { isDaemon = true }
    }
    private val failed = AtomicBoolean()
    private var closed = false
    private var enabled = false
    private var mouseMappable = true
    private var media = 0L
    private var generation = 0L
    private var revision = 0L
    private var geometry: CaptureGeometry? = null
    private var remoteConfigured = false
    private var configured: Future<*>? = null
    private var released: Future<*>? = null
    private val lost: (String) -> Unit = { fail(it) }

    init { endpoint.lost.add(lost) }

    override fun activate(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean): Boolean {
        synchronized(gate) { this.media = media; this.generation = generation }
        return updateGeometry(media, generation, geometry, enabled)
    }

    override fun updateGeometry(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean): Boolean = synchronized(gate) {
        if (closed || failed.get() || !endpoint.alive || media != this.media || generation != this.generation) return false
        this.geometry = geometry
        mouseMappable = true
        this.enabled = enabled
        val current = ++revision
        discardEvents()
        configured = worker.submit {
            invoke(current) {
                endpoint.service.configure(media, generation, current, geometry.displayWidth, geometry.displayHeight, enabled)
                    .also { if (it.isEmpty()) remoteConfigured = true }
            }
        }
        enabled
    }

    override fun awaitReady() { configured?.get(5, TimeUnit.SECONDS); check(!failed.get()) { "${kind.label} 输入服务准备失败" } }

    override fun enqueue(media: Long, generation: Long, event: HostInputEvent): Boolean = synchronized(gate) {
        if (closed || failed.get() || !endpoint.alive || !authorized() || media != this.media || generation != this.generation) return false
        // 旋转和重新协商期间丢弃旧坐标事件，等待新几何生效。
        if (!enabled) return true
        if (event.kind == 5 && event.text.size !in 1..UnicodeTextInput.MAX_BYTES) {
            fail("${kind.label} 文本必须是 1 到 1024 字节的 UTF-8")
            return false
        }
        if (event.kind == 2 && event.action == 1 && !mouseMappable) return true
        val mapping = geometry ?: return true
        val mapped = if (event.kind == 1 || event.kind == 6) {
            val point = DisplayInputGeometry.mapVideoPoint(event.x, event.y, mapping)
            if (event.kind == 1) mouseMappable = point != null
            if (point == null) {
                if (event.kind == 6 && event.action in listOf(2, 4, 7)) event.copy(x = -1.0, y = -1.0)
                else return true
            } else event.copy(x = point.x.toDouble(), y = point.y.toDouble())
        } else if (event.kind == 5) event.copy(text = event.text.copyOf()) else event
        val tail = tasks.peekLast()
        if (mapped.move && tail is EventTask && tail.version == revision && tail.event.move &&
            tail.event.kind == mapped.kind && tail.event.pointerId == mapped.pointerId) {
            tail.event = mapped
            return true
        }
        try {
            worker.execute(EventTask(revision, mapped))
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            tasks.removeIf { it is EventTask && it.event.move }
            if (mapped.move && tasks.remainingCapacity() == 0) {
                true
            } else {
                try {
                    worker.execute(EventTask(revision, mapped))
                    true
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    if (mapped.move) true
                    else { fail("${kind.label} 输入队列已满，当前控制已停止"); false }
                }
            }
        }
    }

    private inner class EventTask(val version: Long, @Volatile var event: HostInputEvent) : Runnable {
        override fun run() {
            val value = synchronized(gate) {
                if (closed || !enabled || failed.get() || version != revision || !authorized()) return
                event
            }
            invoke(version, fatal = true) {
                if (value.kind == 5) endpoint.service.submitText(media, generation, version, value.text)
                else endpoint.service.submit(media, generation, version, value.kind, value.x, value.y, value.action,
                    value.pointerId, value.keyCode, value.modifiers, value.flags, value.pressure)
            }
        }
    }

    private fun invoke(version: Long, fatal: Boolean = true, action: () -> String) {
        if (synchronized(gate) { closed || failed.get() || version != revision || !authorized() }) return
        val error = try { action() } catch (error: Exception) { "${kind.label} 输入服务调用失败：${error.message}" }
        if (error.isNotEmpty() && fatal && synchronized(gate) { !closed && version == revision }) fail(error)
    }

    private fun fail(detail: String) {
        if (!failed.compareAndSet(false, true)) return
        synchronized(gate) { enabled = false; revision++; discardEvents() }
        endpoint.failed(endpoint, detail)
        release()
        failure(detail)
    }

    private fun discardEvents() { tasks.removeAll { it is EventTask } }

    override fun pauseAndJoin() {
        val pending = synchronized(gate) {
            if (closed) return
            enabled = false
            val current = ++revision
            discardEvents()
            val mapping = geometry ?: return
            worker.submit {
                val result = endpoint.service.configure(media, generation, current, mapping.displayWidth, mapping.displayHeight, false)
                check(result.isEmpty()) { result }
                remoteConfigured = true
            }
        }
        pending.get(5, TimeUnit.SECONDS)
    }

    override fun release(): Unit = synchronized(gate) {
        if (closed) return
        closed = true; enabled = false; revision++
        endpoint.retiring = true
        discardEvents()
        endpoint.lost.remove(lost)
        released = worker.submit {
            try {
                if (endpoint.alive && remoteConfigured) {
                    val error = endpoint.service.release(media, generation)
                    if (error.isNotEmpty()) reportReleaseFailure(error)
                }
            } catch (error: Exception) {
                reportReleaseFailure("${kind.label} 输入释放失败：${error.message}")
            } finally {
                runCatching { endpoint.service.destroy() }
                endpoint.close(endpoint)
            }
        }
        worker.shutdown()
    }

    private fun reportReleaseFailure(detail: String) {
        endpoint.failed(endpoint, detail)
        if (failed.compareAndSet(false, true)) failure(detail)
    }

    override fun releaseAndJoin() { release(); released?.get(12, TimeUnit.SECONDS) }
}
