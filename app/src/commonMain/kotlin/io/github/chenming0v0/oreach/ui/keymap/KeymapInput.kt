// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

import io.github.chenming0v0.oreach.ui.session.*

/** x/y为以轮盘中心为原点、半径为1的坐标；中心死区内释放方向。 */
fun keymapButtons(key: KeymapKey, x: Float = 0f, y: Float = 0f): List<RemoteButton> = when (key.type) {
    KeymapKeyType.KEY -> remoteChord(key.label)
    KeymapKeyType.MOUSE -> listOf(RemoteButton.Mouse(when (key.label) {
        "L" -> RemoteMouseButton.LEFT; "R" -> RemoteMouseButton.RIGHT; else -> RemoteMouseButton.MIDDLE
    }))
    KeymapKeyType.JOY -> buildList {
        val wasd = key.label == "WASD"
        if (y < -0.25f) add(RemoteButton.Keyboard(if (wasd) RemoteKey.W else RemoteKey.UP))
        if (x < -0.25f) add(RemoteButton.Keyboard(if (wasd) RemoteKey.A else RemoteKey.LEFT))
        if (y > 0.25f) add(RemoteButton.Keyboard(if (wasd) RemoteKey.S else RemoteKey.DOWN))
        if (x > 0.25f) add(RemoteButton.Keyboard(if (wasd) RemoteKey.D else RemoteKey.RIGHT))
    }
    else -> emptyList()
}
