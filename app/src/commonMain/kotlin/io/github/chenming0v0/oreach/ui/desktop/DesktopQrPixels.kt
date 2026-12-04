// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

class DesktopQrPixels(val size: Int, private val darkModules: BooleanArray) {
    init { require(size > 0 && darkModules.size == size * size) }
    fun darkAt(x: Int, y: Int): Boolean = darkModules[y * size + x]
}
