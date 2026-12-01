// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

/** 键盘物理键；普通字母不隐含Shift，Unicode文本走Text事件。 */
enum class RemoteKey(val label: String) {
    A("A"),
    B("B"),
    C("C"),
    D("D"),
    E("E"),
    F("F"),
    G("G"),
    H("H"),
    I("I"),
    J("J"),
    K("K"),
    L("L"),
    M("M"),
    N("N"),
    O("O"),
    P("P"),
    Q("Q"),
    R("R"),
    S("S"),
    T("T"),
    U("U"),
    V("V"),
    W("W"),
    X("X"),
    Y("Y"),
    Z("Z"),
    DIGIT_0("0"),
    DIGIT_1("1"),
    DIGIT_2("2"),
    DIGIT_3("3"),
    DIGIT_4("4"),
    DIGIT_5("5"),
    DIGIT_6("6"),
    DIGIT_7("7"),
    DIGIT_8("8"),
    DIGIT_9("9"),
    F1("F1"),
    F2("F2"),
    F3("F3"),
    F4("F4"),
    F5("F5"),
    F6("F6"),
    F7("F7"),
    F8("F8"),
    F9("F9"),
    F10("F10"),
    F11("F11"),
    F12("F12"),
    CTRL("Ctrl"),
    SHIFT("Shift"),
    ALT("Alt"),
    META("Win"),
    ESCAPE("Esc"),
    ENTER("Enter"),
    SPACE("Space"),
    TAB("Tab"),
    BACKSPACE("Backspace"),
    CAPS_LOCK("CapsLock"),
    PRINT_SCREEN("PrtSc"),
    SCROLL_LOCK("ScrLk"),
    PAUSE("Pause"),
    INSERT("Ins"),
    DELETE("Del"),
    HOME("Home"),
    END("End"),
    PAGE_UP("PgUp"),
    PAGE_DOWN("PgDn"),
    UP("↑"),
    DOWN("↓"),
    LEFT("←"),
    RIGHT("→"),
    MENU("Menu"),
    MINUS("-"),
    EQUAL("="),
    LEFT_BRACKET("["),
    RIGHT_BRACKET("]"),
    BACKSLASH("\\"),
    SEMICOLON(";"),
    QUOTE("'"),
    COMMA(","),
    PERIOD("."),
    SLASH("/"),
    GRAVE("`"),
    NUM_LOCK("NumLk"),
    NUMPAD_0("Num0"),
    NUMPAD_1("Num1"),
    NUMPAD_2("Num2"),
    NUMPAD_3("Num3"),
    NUMPAD_4("Num4"),
    NUMPAD_5("Num5"),
    NUMPAD_6("Num6"),
    NUMPAD_7("Num7"),
    NUMPAD_8("Num8"),
    NUMPAD_9("Num9"),
    NUMPAD_DIVIDE("Num/"),
    NUMPAD_MULTIPLY("Num*"),
    NUMPAD_DECIMAL("Num."),
    NUMPAD_ENTER("NumEnter");
}
enum class RemoteMouseButton { LEFT, RIGHT, MIDDLE }
sealed interface RemoteButton {
    data class Keyboard(val key: RemoteKey) : RemoteButton
    data class Mouse(val button: RemoteMouseButton) : RemoteButton
}
sealed interface RemoteInputEvent {
    data class Button(val button: RemoteButton, val down: Boolean) : RemoteInputEvent
    data class Text(val text: String) : RemoteInputEvent
    /** 一格滚轮=120；正值为向上/向右。 */
    data class Scroll(val horizontal: Int, val vertical: Int) : RemoteInputEvent
    /** 相对位移，单位为当前媒体内容宽/高的比例，平台换算到远端像素。 */
    data class RelativePointer(val dx: Float, val dy: Float) : RemoteInputEvent
}

fun remoteButton(label: String): RemoteButton? = when (label.trim()) {
    "左键" -> RemoteButton.Mouse(RemoteMouseButton.LEFT)
    "右键" -> RemoteButton.Mouse(RemoteMouseButton.RIGHT)
    "中键" -> RemoteButton.Mouse(RemoteMouseButton.MIDDLE)
    "Caps", "Caps Lock" -> RemoteButton.Keyboard(RemoteKey.CAPS_LOCK)
    "⌫" -> RemoteButton.Keyboard(RemoteKey.BACKSPACE)
    else -> RemoteKey.entries.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) }?.let { RemoteButton.Keyboard(it) }
}

/** 未识别的键位整组拒绝，避免只发送修饰键的一部分。 */
fun remoteChord(label: String): List<RemoteButton> {
    val labels = label.split('+')
    val buttons = labels.mapNotNull(::remoteButton)
    return if (buttons.size == labels.size) buttons.distinct() else emptyList()
}

/** 每个触点持有自己的按键；共享修饰键直到最后一个触点释放才抬起。 */
class RemoteInputController(
    private val allowed: () -> Boolean,
    private val emit: (RemoteInputEvent) -> Unit,
) {
    private val owners = mutableMapOf<Any, List<RemoteButton>>()
    private val held = mutableListOf<RemoteButton>()
    val enabled get() = allowed()

    fun press(owner: Any, buttons: List<RemoteButton>) {
        if (!allowed()) { releaseAll(); return }
        val next = buttons.distinct()
        val previous = owners[owner].orEmpty()
        owners[owner] = next
        previous.asReversed().filterNot { it in next }.forEach { button ->
            if (owners.values.none { button in it }) up(button)
        }
        next.forEach { button ->
            if (button !in held) { held += button; emit(RemoteInputEvent.Button(button, true)) }
        }
    }
    fun release(owner: Any) {
        val previous = owners.remove(owner).orEmpty()
        previous.asReversed().forEach { button -> if (owners.values.none { button in it }) up(button) }
    }
    private fun up(button: RemoteButton) {
        if (held.remove(button)) emit(RemoteInputEvent.Button(button, false))
    }
    fun releaseAll() {
        owners.clear()
        held.toList().asReversed().forEach(::up)
    }
    fun tap(buttons: List<RemoteButton>) {
        val owner = Any()
        try { press(owner, buttons) } finally { release(owner) }
    }
    fun chord(label: String) = tap(remoteChord(label))
    fun text(value: String) { if (allowed() && value.isNotEmpty()) emit(RemoteInputEvent.Text(value)) }
    fun scroll(horizontal: Int = 0, vertical: Int) {
        if (allowed()) emit(RemoteInputEvent.Scroll(horizontal, vertical))
    }
    fun move(dx: Float, dy: Float) {
        if (allowed()) emit(RemoteInputEvent.RelativePointer(dx, dy))
    }
}
