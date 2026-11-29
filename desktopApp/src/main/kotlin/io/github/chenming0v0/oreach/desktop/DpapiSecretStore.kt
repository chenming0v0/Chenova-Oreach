// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import io.github.chenming0v0.oreach.SecretStore
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat

internal class DpapiSecretStore(private val directory: Path) : SecretStore {
    init {
        Files.createDirectories(directory)
    }

    private fun entropy(key: String): ByteArray {
        require(key.isNotEmpty()) { "安全存储键不能为空。" }
        return "Chenova/Oreach-Control2/v1/$key".toByteArray(Charsets.UTF_8)
    }

    private fun file(key: String): Path {
        val digest = MessageDigest.getInstance("SHA-256").digest(entropy(key))
        return directory.resolve("${HexFormat.of().formatHex(digest)}.dpapi")
    }

    @Synchronized
    override fun read(key: String): String? {
        val encrypted = try {
            Files.readAllBytes(file(key))
        } catch (_: NoSuchFileException) {
            return null
        }
        val plaintext = Crypt32Util.cryptUnprotectData(
            encrypted, entropy(key), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, null,
        )
        return try {
            plaintext.toString(Charsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    override fun write(key: String, value: String) {
        val destination = file(key)
        val plaintext = value.toByteArray(Charsets.UTF_8)
        val encrypted = try {
            // 不使用 LOCAL_MACHINE，密文仅能由当前 Windows 用户解密。
            Crypt32Util.cryptProtectData(
                plaintext, entropy(key), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN,
                "Chenova Oreach Control2", null,
            )
        } finally {
            plaintext.fill(0)
        }
        val temporary = Files.createTempFile(directory, ".secret-", ".tmp")
        try {
            Files.write(temporary, encrypted)
            try {
                Files.move(temporary, destination, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, destination, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    @Synchronized
    override fun delete(key: String) {
        Files.deleteIfExists(file(key))
    }

    fun <T> withIdentityLock(block: () -> T): T = synchronized(identityMonitor) {
        FileChannel.open(directory.resolve("identity.lock"), CREATE, WRITE).use { channel ->
            channel.lock().use { block() }
        }
    }

    private companion object {
        val identityMonitor = Any()
    }
}
