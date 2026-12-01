// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.settings

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary

internal interface PowerRequestApi {
    fun create(): Long
    fun setSystemRequired(handle: Long)
    fun clearSystemRequired(handle: Long)
    fun close(handle: Long)
}

internal class WindowsPowerRequestApi(private val reason: String = "辰夕易达：用户已启用应用运行期间防止空闲休眠") : PowerRequestApi {
    private interface KernelPower : StdCallLibrary {
        fun PowerCreateRequest(context: Pointer): Pointer?
        fun PowerSetRequest(handle: Pointer, type: Int): Boolean
        fun PowerClearRequest(handle: Pointer, type: Int): Boolean
        fun CloseHandle(handle: Pointer): Boolean
    }
    private val api by lazy { Native.load("kernel32", KernelPower::class.java) }
    private fun failed(operation: String): Nothing = error("$operation 失败（Windows 错误 ${Native.getLastError()}）")

    override fun create(): Long {
        val text = (reason + '\u0000').toByteArray(Charsets.UTF_16LE)
        // REASON_CONTEXT 含完整 union：x64 为 32 字节，x86 为 24 字节；SimpleReasonString 位于偏移 8。
        Memory(16L + 2 * Native.POINTER_SIZE).use { context ->
            Memory(text.size.toLong()).use { message ->
                context.clear()
                message.write(0, text, 0, text.size)
                context.setInt(0, 0) // POWER_REQUEST_CONTEXT_VERSION
                context.setInt(4, 1) // POWER_REQUEST_CONTEXT_SIMPLE_STRING
                context.setPointer(8, message)
                val handle = Pointer.nativeValue(api.PowerCreateRequest(context))
                if (handle == 0L || handle == -1L || (Native.POINTER_SIZE == 4 && handle == 0xffffffffL)) failed("PowerCreateRequest")
                return handle
            }
        }
    }
    override fun setSystemRequired(handle: Long) {
        if (!api.PowerSetRequest(Pointer(handle), 1)) failed("PowerSetRequest")
    }
    override fun clearSystemRequired(handle: Long) {
        if (!api.PowerClearRequest(Pointer(handle), 1)) failed("PowerClearRequest")
    }
    override fun close(handle: Long) {
        if (!api.CloseHandle(Pointer(handle))) failed("CloseHandle")
    }
}

/** 句柄由窗口所有者串行访问，可跨 IO 线程释放；关闭失败时保留句柄供下一次清理重试。 */
internal class PowerRequestLease(private val api: PowerRequestApi) : AutoCloseable {
    private var handle: Long? = null
    var active: Boolean = false
        private set
    internal val hasHandle: Boolean get() = handle != null

    fun setRequired(enabled: Boolean) {
        if (!enabled) { close(); return }
        if (active) return
        val current = handle ?: api.create().also { handle = it }
        try {
            api.setSystemRequired(current)
            active = true
        } catch (error: Throwable) {
            try { close() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }

    override fun close() {
        val current = handle ?: return
        var failure: Throwable? = null
        if (active) {
            try { api.clearSystemRequired(current); active = false }
            catch (error: Throwable) { failure = error }
        }
        try {
            // 即使 Clear 失败，也尝试关闭最后一个句柄，确保系统回收请求。
            api.close(current)
            handle = null
            active = false
        } catch (error: Throwable) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        }
        failure?.let { throw it }
    }
}
