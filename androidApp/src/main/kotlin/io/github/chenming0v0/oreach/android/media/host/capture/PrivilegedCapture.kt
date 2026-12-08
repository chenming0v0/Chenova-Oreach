// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import android.os.Binder
import android.view.Surface
import io.github.chenming0v0.oreach.android.media.host.input.ShizukuConnection
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Surface 跨 Binder 交给所选特权进程，编码和传输继续留在应用进程。 */
internal class PrivilegedCapture(private val endpoint: ShizukuConnection.Endpoint) : AutoCloseable {
    private val remote = IPrivilegedCaptureService.Stub.asInterface(endpoint.service.captureService())
    private val owner = Binder()
    private val closed = AtomicBoolean()
    @Volatile var audioAvailable = false
        private set
    private var failure: ((String) -> Unit)? = null
    private val lost: (String) -> Unit = { failure?.invoke(it) }

    init {
        check(endpoint.alive && !endpoint.retiring) { "特权服务已失效" }
        checkResult(remote.attachOwner(owner))
        endpoint.lost.add(lost)
    }
    fun onFailure(callback: (String) -> Unit) { failure = callback }
    fun prepareAudio(): Boolean {
        if (!closed.get()) audioAvailable = runCatching { remote.startAudio() }.getOrDefault(false)
        return audioAvailable
    }
    fun attach(surface: Surface?, width: Int, height: Int, dpi: Int, sourceWidth: Int, sourceHeight: Int) {
        check(!closed.get() && endpoint.alive) { "特权截屏服务已关闭" }
        checkResult(remote.setSurface(surface, width, height, dpi, sourceWidth, sourceHeight))
    }
    fun readAudio(destination: ByteBuffer, frames: Int): Int {
        if (closed.get() || !audioAvailable || frames !in 1..16384 || destination.capacity() < frames * 4) return -1
        val pcm = runCatching { remote.readAudio(frames) }.getOrNull() ?: return -1
        if (pcm.size != frames * 4) return -1
        destination.clear(); destination.put(pcm)
        return frames
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        endpoint.lost.remove(lost)
        runCatching { remote.stop() }
    }
    private fun checkResult(value: String) { check(value.isEmpty()) { value } }
}
