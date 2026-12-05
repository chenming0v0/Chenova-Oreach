// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore

enum class ThemeMode(val label: String) { System("跟随系统"), Light("浅色"), Dark("深色") }
const val APP_VERSION = "0.2.0-control2.1-beta.3.10"

class ThemePreferences(private val secrets: SecretStore) {
    fun load(): ThemeMode = ThemeMode.entries.firstOrNull { it.name == secrets.read("theme") } ?: ThemeMode.Dark
    fun save(mode: ThemeMode) = secrets.write("theme", mode.name)
}
