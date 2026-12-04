// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.LongByReference
import java.awt.Canvas
import java.nio.file.Path

internal interface RegistryApi : Library {
    fun oreach_media_register_surface_v1(token: Long, registration: Pointer, output: LongByReference, error: Pointer): Int
    fun oreach_media_unregister_surface_v1(token: Long, surface: Long, error: Pointer): Int
}

class DesktopMediaNativeFailure(val code: Int, message: String) : IllegalStateException(message)

/** token 必须来自同一 Engine 的本机 getter；窗口对象不进入业务 JSON。 */
class DesktopMediaRegistry(engineLibrary: Path, private val platformToken: Long) {
    private val api: RegistryApi
    init {
        require(engineLibrary.isAbsolute && platformToken != 0L)
        check(Native.POINTER_SIZE == 8)
        api = Native.load(engineLibrary.toRealPath().toString(), RegistryApi::class.java)
    }
    fun register(canvas: Canvas): Long {
        check(java.awt.EventQueue.isDispatchThread() && canvas.isDisplayable)
        val registration = Memory(40).apply {
            clear(); setInt(0, 1); setInt(4, 40); setInt(8, 1)
            setPointer(16, Native.getComponentPointer(canvas))
        }
        val output = LongByReference()
        call { api.oreach_media_register_surface_v1(platformToken, registration, output, it) }
        check(output.value != 0L)
        return output.value
    }
    /** busy 保留可重试注销状态，调用者等待完整 stop 后重试。 */
    fun unregister(surface: Long) = call {
        api.oreach_media_unregister_surface_v1(platformToken, surface, it)
    }
    private fun call(body: (Pointer) -> Int) {
        Memory(2048).use { detail ->
            Memory(56).use { error ->
                error.clear(); error.setInt(0, 1); error.setInt(4, 56)
                error.setInt(24, 1); error.setInt(28, 32)
                error.setPointer(32, detail); error.setLong(40, detail.size())
                val rc = body(error)
                if (rc != 0) {
                    val count = error.getLong(48)
                    val text = if (count in 1..detail.size()) String(detail.getByteArray(0, count.toInt()), Charsets.UTF_8)
                        else "Windows 媒体平台注册失败：$rc"
                    throw DesktopMediaNativeFailure(rc, text)
                }
            }
        }
    }
}
