// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.storage

import java.nio.file.Files
import java.nio.file.Path

actual object PlatformStorage {
    private fun dataDir(): Path = run {
        System.getProperty("mofo.dataDir")?.takeIf { it.isNotBlank() }?.let { return Path.of(it) }
        val base = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
        Path.of(base, "MoFo")
    }

    actual fun read(name: String): String? = runCatching {
        val file = dataDir().resolve(name)
        if (Files.isRegularFile(file)) Files.readString(file) else null
    }.getOrNull()

    actual fun write(name: String, content: String) {
        runCatching {
            val dir = dataDir()
            Files.createDirectories(dir)
            Files.writeString(dir.resolve(name), content)
        }
    }

    actual fun nowEpochMs(): Long = System.currentTimeMillis()
}
