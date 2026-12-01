// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

/** 存储由宿主实现；键位、外观与手势设置作为同一版本保存。 */
data class KeymapProfile(
    val name: String = "默认方案",
    val keys: List<KeymapKey> = keymapDefaultScheme(),
    val alpha: Int = 85,
    val scale: Int = 0,
    val sensitivity: Int = 50,
    val pinchZoom: Boolean = false,
    val vibrate: Boolean = true,
    val view3d: Keymap3D = Keymap3D(),
)
interface KeymapStorage {
    suspend fun load(profileId: String): KeymapProfile?
    /** 返回前须完成持久化；失败抛异常，界面保留草稿。 */
    suspend fun save(profileId: String, profile: KeymapProfile)
}
enum class KeymapFunction { KEYBOARD, HIDE_KEYS }
