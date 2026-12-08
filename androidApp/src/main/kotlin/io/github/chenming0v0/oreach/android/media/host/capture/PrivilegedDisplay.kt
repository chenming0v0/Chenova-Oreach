// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.IBinder
import android.view.Surface

/** 仅在已授权的 Root/Shizuku 进程调用；默认显示镜像，不创建可交互的第二桌面。 */
internal class PrivilegedDisplay : AutoCloseable {
    private var virtual: VirtualDisplay? = null
    private var token: IBinder? = null
    private var surface: Surface? = null
    private val control by lazy { Class.forName("android.view.SurfaceControl") }
    private val integer = Int::class.javaPrimitiveType!!

    fun attach(value: Surface?, width: Int, height: Int, dpi: Int, sourceWidth: Int, sourceHeight: Int) {
        require(width > 0 && height > 0 && dpi > 0)
        if (virtual == null && token == null) {
            check(value != null && value.isValid) { "编码器 Surface 已失效" }
            try {
                val method = DisplayManager::class.java.getMethod("createVirtualDisplay", String::class.java,
                    integer, integer, integer, Surface::class.java)
                virtual = method.invoke(null, "Oreach Remote Screen", width, height, 0, value) as? VirtualDisplay
                check(virtual != null) { "系统未创建默认显示镜像" }
            } catch (modern: Exception) {
                try {
                    // 非安全镜像保留 Android 对受保护窗口的遮挡规则。
                    token = control.getMethod("createDisplay", String::class.java, Boolean::class.javaPrimitiveType)
                        .invoke(null, "Oreach Remote Screen", false) as IBinder
                } catch (legacy: Exception) {
                    legacy.addSuppressed(modern)
                    throw IllegalStateException("系统不支持特权屏幕镜像：${legacy.cause?.message ?: legacy.message}", legacy)
                }
            }
        }
        val previous = surface
        try {
            virtual?.let { display ->
                display.resize(width, height, dpi)
                display.surface = value
            }
            token?.let { display ->
                val global = Class.forName("android.hardware.display.DisplayManagerGlobal")
                val manager = global.getMethod("getInstance").invoke(null)
                val info = global.getMethod("getDisplayInfo", integer).invoke(manager, 0)
                check(info != null) { "默认显示已移除" }
                val layer = info.javaClass.getField("layerStack").getInt(info)
                val bounds = MirrorViewport.fit(sourceWidth, sourceHeight, width, height)
                control.getMethod("openTransaction").invoke(null)
                try {
                    control.getMethod("setDisplaySurface", IBinder::class.java, Surface::class.java).invoke(null, display, value)
                    control.getMethod("setDisplayProjection", IBinder::class.java, integer, Rect::class.java, Rect::class.java)
                        .invoke(null, display, 0, Rect(0, 0, sourceWidth, sourceHeight), Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))
                    control.getMethod("setDisplayLayerStack", IBinder::class.java, integer).invoke(null, display, layer)
                } finally { control.getMethod("closeTransaction").invoke(null) }
            }
            surface = value
        } catch (failure: Exception) {
            value?.release()
            throw failure
        } finally { if (previous !== value) previous?.release() }
    }

    override fun close() {
        try { virtual?.release() }
        finally {
            virtual = null
            try { token?.let { control.getMethod("destroyDisplay", IBinder::class.java).invoke(null, it) } }
            finally { token = null; surface?.release(); surface = null }
        }
    }
}
