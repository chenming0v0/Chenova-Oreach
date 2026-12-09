// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 隐藏只改变窗口可见性；退出才交还应用及远控资源。 */
internal class DesktopWindowLifecycle(
    private val trayAvailable: Boolean,
    private val onExit: () -> Unit,
) {
    var visible by mutableStateOf(true)
        private set
    var exiting by mutableStateOf(false)
        private set
    var activationRequest by mutableStateOf(0)
        private set
    var settingsRequest by mutableStateOf(0)
        private set

    fun closeWindow() {
        if (exiting) return
        if (trayAvailable) visible = false else exit()
    }

    fun restoreWindow() {
        if (exiting) return
        visible = true
        activationRequest++
    }

    fun openSettings() {
        if (exiting) return
        settingsRequest++
        restoreWindow()
    }

    fun exit() {
        if (exiting) return
        exiting = true
        onExit()
    }
}
