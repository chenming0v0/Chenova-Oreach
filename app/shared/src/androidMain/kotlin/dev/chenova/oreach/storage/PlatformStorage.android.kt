// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.storage

/**
 * Android 暂不落盘（M3 接入 SharedPreferences）；返回 null，UI 使用默认值。
 */
actual object PlatformStorage {
    actual fun read(name: String): String? = null

    actual fun write(name: String, content: String) = Unit

    actual fun nowEpochMs(): Long = System.currentTimeMillis()
}
