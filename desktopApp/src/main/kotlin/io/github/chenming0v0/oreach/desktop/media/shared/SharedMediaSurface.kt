// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.media.client.*
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions
import java.awt.*
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.nio.file.Path
import javax.swing.JFrame
import javax.swing.WindowConstants
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing

internal interface SharedMediaSurface {
    suspend fun ready(): ULong
    fun bind(target: MediaTarget, active: () -> Boolean)
    fun bind(target: MediaTarget, inputBarrier: MediaInputBarrier?, active: () -> Boolean) { bind(target, active) }
    fun geometry(width: Int, height: Int) { }
    fun presentation(width: Int, height: Int, localCursor: Boolean) { }
    suspend fun input(enabled: Boolean, options: RemoteSurfaceOptions? = null)
    fun fullscreen(enabled: Boolean)
    fun show()
    suspend fun close()
}
internal fun interface SharedSurfaceFactory {
    suspend fun create(token: ULong, send: suspend (String) -> Unit, stopNative: suspend () -> Unit,
        onClose: () -> Unit, onFailure: (Throwable) -> Unit): SharedMediaSurface
}
internal class WindowsSharedSurfaceFactory(private val library: Path) : SharedSurfaceFactory {
    override suspend fun create(token: ULong, send: suspend (String) -> Unit, stopNative: suspend () -> Unit,
        onClose: () -> Unit, onFailure: (Throwable) -> Unit): SharedMediaSurface =
        WindowsSharedSurface(library, token, send, stopNative, onClose, onFailure)
}

/** JFrame不由Compose分支持有；仅在Closed/join/注销全部成功后dispose。所有方法在EDT执行。 */
private class WindowsSharedSurface(
    library: Path, token: ULong, private val send: suspend (String) -> Unit,
    stopNative: suspend () -> Unit, onClose: () -> Unit, private val onFailure: (Throwable) -> Unit,
) : SharedMediaSurface {
    private val registered = CompletableDeferred<ULong>()
    private val lifecycle = DesktopMediaLifecycle(DesktopMediaRegistry(library, token.toLong()), stopNative,
        { registered.complete(it.toULong()) }, { registered.completeExceptionally(it); onFailure(it) })
    private val canvas = object : Canvas() {
        private var attached = false
        private val ime = DesktopImeRequests(this)
        override fun getInputMethodRequests() = ime
        init { background = Color.BLACK; preferredSize = Dimension(1280, 720); ignoreRepaint = true }
        override fun addNotify() {
            super.addNotify()
            if (!attached) try { lifecycle.attach(this, null); attached = true }
            catch (failure: Exception) { registered.completeExceptionally(failure); onFailure(failure) }
        }
        override fun removeNotify() { lifecycle.requestRemoval { destroyPeer() } }
        private fun destroyPeer() { attached = false; super.removeNotify() }
        override fun paint(g: Graphics) = Unit
        override fun update(g: Graphics) = Unit
    }
    private val window = JFrame("辰夕易达 · 远程画面").apply {
        defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) { onClose() }
        })
        contentPane.add(canvas); setLocationByPlatform(true)
    }
    private val full = DesktopMediaFullscreen(window)
    private var enabled = false
    private var remoteSize: Pair<Int, Int>? = null
    private var frameSize: Pair<Int, Int>? = null
    private var localCursor = false
    private var target: MediaTarget? = null
    private var inputBarrier: MediaInputBarrier? = null
    private var active: () -> Boolean = { false }
    private var inputOptions: RemoteSurfaceOptions? = null

    override suspend fun ready(): ULong {
        check(EventQueue.isDispatchThread())
        window.pack()
        window.isVisible = true
        return registered.await()
    }
    override fun bind(target: MediaTarget, active: () -> Boolean) = bind(target, null, active)
    override fun bind(target: MediaTarget, inputBarrier: MediaInputBarrier?, active: () -> Boolean) {
        check(EventQueue.isDispatchThread() && this.target == null)
        this.target = target; this.active = active; this.inputBarrier = inputBarrier
    }
    override fun geometry(width: Int, height: Int) {
        check(EventQueue.isDispatchThread())
        require(width in 1..32767 && height in 1..32767)
        remoteSize = width to height
        lifecycle.input?.setDisplaySize(width, height)
    }
    override fun presentation(width: Int, height: Int, localCursor: Boolean) {
        frameSize = width to height
        this.localCursor = localCursor
        lifecycle.input?.setPresentation(width, height, localCursor)
    }
    override suspend fun input(enabled: Boolean, options: RemoteSurfaceOptions?) {
        check(EventQueue.isDispatchThread())
        if (options != null) inputOptions = options
        if (enabled == this.enabled) {
            if (enabled) applyInputOptions(requireNotNull(lifecycle.input))
            return
        }
        if (enabled) {
            val target = requireNotNull(target)
            val size = requireNotNull(remoteSize) { "远端尺寸尚未提供，暂不可控制画面" }
            val mapper = DesktopInputMapper(canvas, target.mediaId, target.generation, size.first, size.second,
                send, onFailure, { this.enabled && active() }, inputBarrier)
            lifecycle.activateInput(mapper)
            this.enabled = true
            applyInputOptions(mapper)
            frameSize?.let { mapper.setPresentation(it.first, it.second, localCursor) }
        } else {
            this.enabled = false
            lifecycle.deactivateInput()
        }
    }
    private fun applyInputOptions(mapper: DesktopInputMapper) {
        val value = inputOptions
        mapper.setSystemKeys(value?.systemKeys ?: true)
        mapper.setRelativeMouse(value?.relativeMouse ?: false)
        mapper.setTextMode(value?.textMode ?: false)
    }
    override fun fullscreen(enabled: Boolean) = full.setEnabled(enabled)
    override fun show() { window.isVisible = true; window.toFront() }
    override suspend fun close() {
        enabled = false
        lifecycle.close()
        withContext(Dispatchers.Swing) { window.dispose() }
    }
}
