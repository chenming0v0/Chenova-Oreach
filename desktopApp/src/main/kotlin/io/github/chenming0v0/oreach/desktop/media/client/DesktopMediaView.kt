// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import javax.swing.JPanel

/** 每次 Surface 重建创建新的 lifecycle；调用方须先 await close() 再移除视图或父窗口。 */
@Composable
fun DesktopMediaView(
    lifecycle: DesktopMediaLifecycle,
    inputFactory: (Canvas) -> DesktopInputMapper?,
    modifier: Modifier = Modifier,
) {
    val panel = remember(lifecycle) {
        JPanel(BorderLayout()).apply {
            background = Color.BLACK
            add(MediaCanvas(lifecycle, inputFactory), BorderLayout.CENTER)
        }
    }
    SwingPanel(factory = { panel }, modifier = modifier)
}

private class MediaCanvas(
    private val lifecycle: DesktopMediaLifecycle,
    private val inputFactory: (Canvas) -> DesktopInputMapper?,
) : DesktopMediaCanvas() {
    private var attached = false
    private val ime = DesktopImeRequests(this)
    override fun getInputMethodRequests() = ime
    init { background = Color.BLACK; preferredSize = Dimension(1280, 720); ignoreRepaint = true }
    override fun addNotify() {
        super.addNotify()
        if (!attached) {
            try {
                val mapper = inputFactory(this)
                lifecycle.attach(this, mapper)
                mapper?.attach(); attached = true
            } catch (failure: Exception) { lifecycle.reportFailure(failure) }
        }
    }
    override fun removeNotify() {
        lifecycle.requestRemoval {
            destroyPeer()
        }
    }
    private fun destroyPeer() { attached = false; super.removeNotify() }
    // SDL 拥有绘制内容；AWT 重绘不覆盖视频。
    override fun paint(g: Graphics) = Unit
    override fun update(g: Graphics) = Unit
}
