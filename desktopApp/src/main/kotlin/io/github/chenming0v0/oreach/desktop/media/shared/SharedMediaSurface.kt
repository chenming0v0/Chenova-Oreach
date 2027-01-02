// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.media.client.*
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions
import java.awt.*
import java.nio.file.Path
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing

internal interface SharedMediaSurface {
    val component: JPanel? get() = null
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
        WindowsSharedSurface(library, token, send, stopNative, onFailure)
}

/** 内嵌面板不由独立 JFrame 持有；仅在 Closed/join/注销全部成功后释放。所有方法在 EDT 执行。 */
private class WindowsSharedSurface(
    library: Path, token: ULong, private val send: suspend (String) -> Unit,
    stopNative: suspend () -> Unit, private val onFailure: (Throwable) -> Unit,
) : SharedMediaSurface {
    private val registered = CompletableDeferred<ULong>()
    private val lifecycle = DesktopMediaLifecycle(DesktopMediaRegistry(library, token.toLong()), stopNative,
        { registered.complete(it.toULong()) }, { registered.completeExceptionally(it); onFailure(it) })
    private val canvas = object : DesktopMediaCanvas() {
        private var attached = false
        private val ime = DesktopImeRequests(this)
        override fun getInputMethodRequests() = ime
        init { background = Color.BLACK; ignoreRepaint = true }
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
    override val component: JPanel = JPanel(BorderLayout()).apply {
        background = Color.BLACK
        isOpaque = true
        add(canvas, BorderLayout.CENTER)
    }
    private var fullscreenHost: Window? = null
    private var full: DesktopMediaFullscreen? = null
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
        // 面板由 RemoteWindow 内的 SwingPanel 挂载，挂载后 addNotify 自动完成原生 Surface 注册。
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
            canvas.requestFocusInWindow()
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
    override fun fullscreen(enabled: Boolean) {
        check(EventQueue.isDispatchThread())
        val host = SwingUtilities.getWindowAncestor(component) ?: fullscreenHost ?: return
        if (fullscreenHost !== host) {
            fullscreenHost = host
            full = DesktopMediaFullscreen(host)
        }
        full?.setEnabled(enabled)
    }
    override fun show() {
        check(EventQueue.isDispatchThread())
        component.isVisible = true
        component.revalidate()
        SwingUtilities.getWindowAncestor(component)?.toFront()
        canvas.requestFocusInWindow()
    }
    override suspend fun close() {
        enabled = false
        lifecycle.close()
        withContext(Dispatchers.Swing) {
            full?.setEnabled(false)
            full = null
            fullscreenHost = null
            component.removeAll()
        }
    }
}
