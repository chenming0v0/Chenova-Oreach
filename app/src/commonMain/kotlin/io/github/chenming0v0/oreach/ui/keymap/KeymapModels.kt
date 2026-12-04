// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

enum class KeymapKeyType { KEY, WHEEL, MOUSE, JOY, FN }

data class KeymapKey(
    val id: Int,
    val type: KeymapKeyType,
    val label: String,
    val icon: String? = null,
    val x: Float,
    val y: Float,
)

enum class KeymapPick { SINGLE, COMBO, VIEW_3D }

enum class KeymapTab(val label: String) {
    MAIN("主键盘"),
    MOUSE("鼠标按键与轮盘"),
    FN("功能键"),
}

enum class KeymapSide { CTRL, NUM }

data class Keymap3D(
    val on: Boolean = true,
    val mode: String = "follow",
    val area: String = "full",
    val x: Int = 40,
    val y: Int = 30,
    val autoHide: Boolean = false,
    val noTap: Boolean = false,
)

/** 键位在画面上的显示名；和原型 keymap.js 的 label() 一致。 */
fun keymapKeyLabel(key: KeymapKey): String = when (key.type) {
    KeymapKeyType.JOY -> "方向轮盘"
    KeymapKeyType.WHEEL -> "滚轮"
    KeymapKeyType.MOUSE -> when (key.label) {
        "L" -> "鼠标左键"
        "R" -> "鼠标右键"
        else -> "鼠标中键"
    }
    else -> key.label
}

fun keymapDefaultScheme(): List<KeymapKey> = listOf(
    KeymapKey(1, KeymapKeyType.KEY, "Esc", null, 4.5f, 9f),
    KeymapKey(2, KeymapKeyType.WHEEL, "", null, 4.5f, 45f),
    KeymapKey(3, KeymapKeyType.JOY, "WASD", null, 16f, 70f),
    KeymapKey(4, KeymapKeyType.KEY, "Alt", null, 33f, 88f),
    KeymapKey(5, KeymapKeyType.KEY, "Ctrl", null, 41f, 88f),
    KeymapKey(6, KeymapKeyType.KEY, "1", null, 95f, 22f),
    KeymapKey(7, KeymapKeyType.KEY, "2", null, 95f, 35f),
    KeymapKey(8, KeymapKeyType.KEY, "3", null, 95f, 48f),
    KeymapKey(9, KeymapKeyType.KEY, "4", null, 95f, 61f),
    KeymapKey(10, KeymapKeyType.MOUSE, "L", null, 74f, 72f),
    KeymapKey(11, KeymapKeyType.MOUSE, "R", null, 83f, 72f),
    KeymapKey(12, KeymapKeyType.KEY, "Space", null, 78f, 89f),
    KeymapKey(13, KeymapKeyType.KEY, "Enter", null, 90f, 89f),
)

@Stable
class KeymapState(
    initial: KeymapProfile = KeymapProfile(),
    val storage: KeymapStorage? = null,
    val profileId: String = "default",
    private val sessionOnly: Boolean = false,
) {
    var on by mutableStateOf(false)
    var name by mutableStateOf("默认方案")
    var keys by mutableStateOf(keymapDefaultScheme())
    var edit by mutableStateOf(false)
    var selectedId by mutableStateOf<Int?>(null)
    var barUp by mutableStateOf(false)
    var pick by mutableStateOf<KeymapPick?>(null)
    var tab by mutableStateOf(KeymapTab.MAIN)
    var side by mutableStateOf(KeymapSide.CTRL)
    var combo by mutableStateOf<List<String>>(emptyList())
    var alpha by mutableStateOf(85)
    var scale by mutableStateOf(0)
    var sensitivity by mutableStateOf(50)
    var pinchZoom by mutableStateOf(false)
    var vibrate by mutableStateOf(true)
    var v3d by mutableStateOf(Keymap3D())

    var saving by mutableStateOf(false)
        private set
    var saveError by mutableStateOf<String?>(null)
        private set
    private var snapshot: KeymapProfile? = null
    private var nextId = 100

    init { applyProfile(initial) }

    fun profile(): KeymapProfile = KeymapProfile(name, keys.toList(), alpha, scale, sensitivity, pinchZoom, vibrate, v3d)

    private fun applyProfile(value: KeymapProfile) {
        name = value.name; keys = value.keys.toList(); alpha = value.alpha; scale = value.scale
        sensitivity = value.sensitivity; pinchZoom = value.pinchZoom; vibrate = value.vibrate; v3d = value.view3d
        nextId = (keys.maxOfOrNull { it.id } ?: 99) + 1
    }

    fun reset() {
        on = false
        name = "默认方案"
        keys = keymapDefaultScheme()
        edit = false
        selectedId = null
        barUp = false
        pick = null
        tab = KeymapTab.MAIN
        side = KeymapSide.CTRL
        combo = emptyList()
        alpha = 85
        scale = 0
        sensitivity = 50
        pinchZoom = false
        vibrate = true
        v3d = Keymap3D()
        snapshot = null
        nextId = (keys.maxOfOrNull { it.id } ?: 99) + 1
    }

    fun toggle() {
        if (saving) return
        on = !on
        if (!on) {
            if (edit) cancelEdit()
            edit = false
            pick = null
            selectedId = null
        }
    }

    fun beginEdit() {
        if (edit || saving) return
        snapshot = profile()
        saveError = null
        edit = true
        selectedId = null
        pick = null
        barUp = false
    }

    fun cancelEdit() {
        if (saving) return
        snapshot?.let(::applyProfile)
        snapshot = null
        saveError = null
        edit = false
        selectedId = null
        pick = null
    }

    suspend fun saveEdit(): Boolean {
        if (!edit || saving) return false
        val target = storage
        if (target == null && !sessionOnly) { saveError = "尚未接入键位存储"; return false }
        val written = profile()
        saving = true
        saveError = null
        try {
            target?.save(profileId, written)
            snapshot = written
            if (profile() == written) { edit = false; selectedId = null; pick = null }
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            saveError = error.message ?: "键位保存失败"
            return false
        } finally { saving = false }
    }

    fun clearKeys() {
        keys = emptyList()
        selectedId = null
    }

    fun select(id: Int?) {
        selectedId = id
    }

    fun toggleSelection(id: Int) {
        selectedId = if (selectedId == id) null else id
    }

    fun moveKey(id: Int, x: Float, y: Float) {
        keys = keys.map {
            if (it.id == id) it.copy(x = x.coerceIn(3f, 97f), y = y.coerceIn(5f, 95f)) else it
        }
    }

    fun deleteKey(id: Int) {
        keys = keys.filterNot { it.id == id }
        if (selectedId == id) selectedId = null
    }

    fun addKey(type: KeymapKeyType, label: String, icon: String? = null): KeymapKey {
        val key = KeymapKey(
            id = nextId++,
            type = type,
            label = label,
            icon = icon,
            x = 50f,
            y = 42f,
        )
        keys = keys + key
        selectedId = key.id
        pick = null
        return key
    }

    fun addCombo(): KeymapKey? {
        if (combo.size < 2) return null
        val key = KeymapKey(
            id = nextId++,
            type = KeymapKeyType.KEY,
            label = combo.joinToString("+"),
            x = 50f,
            y = 42f,
        )
        keys = keys + key
        selectedId = key.id
        combo = emptyList()
        pick = null
        return key
    }

    fun enterPick(pick: KeymapPick?) {
        this.pick = pick
        tab = KeymapTab.MAIN
        combo = emptyList()
        barUp = false
    }

    fun switchTab(tab: KeymapTab) {
        this.tab = tab
    }

    fun set3d(transform: (Keymap3D) -> Keymap3D) {
        v3d = transform(v3d)
    }
}

@Composable
fun rememberKeymapState(initial: KeymapProfile = KeymapProfile(), storage: KeymapStorage? = null, profileId: String = "default"): KeymapState =
    remember(storage, profileId) { KeymapState(initial, storage, profileId) }
