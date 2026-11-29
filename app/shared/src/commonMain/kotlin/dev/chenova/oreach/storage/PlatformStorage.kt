// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.storage

/**
 * 平台本地存储：桌面写入应用数据目录，Android 在 M3 接入 SharedPreferences。
 */
expect object PlatformStorage {
    fun read(name: String): String?

    fun write(name: String, content: String)

    fun nowEpochMs(): Long
}
