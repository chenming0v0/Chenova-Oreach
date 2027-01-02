// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 同一个数据目录只允许运行一个正式桌面实例：
 * 避免托盘常驻时重复启动第二个进程共享同一设备身份和刷新凭据，导致服务端互踢设备令牌或并发覆盖会话。
 */
internal class DesktopSingleInstance private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
    private val eventName: String,
) : AutoCloseable {
    suspend fun awaitActivation(onActivate: () -> Unit) {
        val kernel = Kernel32.INSTANCE
        val event = kernel.CreateEvent(null, false, false, eventName) ?: return
        try {
            while (currentCoroutineContext().isActive) {
                val signalled = withContext(Dispatchers.IO) {
                    when (kernel.WaitForSingleObject(event, 1000)) {
                        WinBase.WAIT_OBJECT_0 -> true
                        WinError.WAIT_TIMEOUT -> false
                        else -> null
                    }
                } ?: break
                if (signalled) onActivate()
            }
        } finally {
            kernel.CloseHandle(event)
        }
    }

    override fun close() {
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    companion object {
        fun tryAcquire(dataDirectory: Path, signalExisting: Boolean = true): DesktopSingleInstance? {
            Files.createDirectories(dataDirectory)
            val lockFile = dataDirectory.resolve("instance.lock")
            val channel = FileChannel.open(lockFile, CREATE, WRITE)
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (error: Throwable) {
                runCatching { channel.close() }
                throw error
            }
            val eventName = activationEventName(dataDirectory)
            if (lock == null) {
                runCatching { channel.close() }
                if (signalExisting) signalActivation(eventName)
                return null
            }
            return DesktopSingleInstance(channel, lock, eventName)
        }

        private fun activationEventName(dataDirectory: Path): String {
            val normalized = runCatching { dataDirectory.toRealPath() }
                .getOrDefault(dataDirectory.toAbsolutePath().normalize())
                .toString()
                .lowercase()
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalized.toByteArray(Charsets.UTF_8))
            val suffix = HexFormat.of().formatHex(digest).take(16)
            return "Local\\Chenova.Oreach.Activate.$suffix"
        }

        private fun signalActivation(eventName: String) {
            runCatching {
                val kernel = Kernel32.INSTANCE
                val handle = kernel.OpenEvent(WinNT.EVENT_MODIFY_STATE, false, eventName) ?: return
                try {
                    kernel.SetEvent(handle)
                } finally {
                    kernel.CloseHandle(handle)
                }
            }
        }
    }
}
