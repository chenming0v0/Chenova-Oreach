// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.InputPauseToken
import io.github.chenming0v0.oreach.ui.session.RemoteKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** 复用冻结media.input；所有自定义键盘事件按提交顺序发送并检查整批接收。 */
internal class UiInputSender(
    private val engine: EnginePort,
    private val snapshot: () -> UiSnapshot,
    private val stopAfterFailure: () -> Unit,
    private val inputBarrier: () -> MediaInputBarrier?,
) {
    constructor(engine: EnginePort, snapshot: () -> UiSnapshot, stopAfterFailure: () -> Unit) :
        this(engine, snapshot, stopAfterFailure, { null })
    private val gate = Mutex()
    private var owner: MediaTarget? = null
    private val keys = mutableSetOf<String>()
    private val buttons = mutableSetOf<String>()

    private var inputToken: InputPauseToken? = null

    suspend fun send(action: UiAction.SendInput): UiResult = gate.withLock {
        val barrier = inputBarrier() ?: return@withLock sendCurrent(action)
        val token = action.token ?: return@withLock UiResult.Unavailable("输入缺少入队时的流代次")
        if (token.target != action.target) return@withLock UiResult.Completed("已丢弃其他会话的输入")
        var result: UiResult = UiResult.Completed("已丢弃切换前的旧输入")
        barrier.send(token) {
            if (inputToken != token) { keys.clear(); buttons.clear(); inputToken = token }
            result = sendCurrent(action)
        }
        result
    }

    private suspend fun sendCurrent(action: UiAction.SendInput): UiResult = run {
        val target = action.target ?: return@run UiResult.Unavailable("输入缺少当前媒体目标")
        if (snapshot().media.target != target) return@run UiResult.Unavailable("会话已变化，已丢弃旧输入")
        if (owner != target) { keys.clear(); buttons.clear(); owner = target }
        val input = action.input
        val releasing = when (input) {
            UiInput.ReleaseAll -> true
            is UiInput.Key -> !input.down && input.code in keys
            is UiInput.MouseButton -> !input.down && input.button in buttons
            else -> false
        }
        if (!snapshot().inputAllowed && !releasing) return@run UiResult.Unavailable("当前会话不允许发送输入")
        if (input == UiInput.ReleaseAll && keys.isEmpty() && buttons.isEmpty()) return@run UiResult.Completed("输入已释放")
        val events = try { events(input) } catch (_: IllegalArgumentException) {
            return@run UiResult.Unavailable("该输入无法映射到当前远端协议")
        }
        try {
            for (batch in events.chunked(32)) {
                check(snapshot().media.target == target && (releasing || snapshot().inputAllowed)) { "会话输入已关闭" }
                request(target, batch)
            }
            when (input) {
                is UiInput.Key -> if (input.down) keys.add(input.code) else keys.remove(input.code)
                is UiInput.MouseButton -> if (input.down) buttons.add(input.button) else buttons.remove(input.button)
                UiInput.ReleaseAll -> { keys.clear(); buttons.clear() }
                else -> Unit
            }
            UiResult.Completed("输入已被媒体队列接收", inputEcho(input))
        } catch (cancelled: CancellationException) {
            if (snapshot().media.target == target) stopAfterFailure()
            throw cancelled
        } catch (_: Exception) {
            // 部分接收也必须释放；后续停机流程会继续释放原生所有者。
            if (snapshot().media.target == target) {
                try { request(target, listOf(event("release_all"))) }
                catch (cancelled: CancellationException) { if (snapshot().media.target == target) stopAfterFailure(); throw cancelled } catch (_: Exception) { }
            }
            keys.clear(); buttons.clear()
            if (snapshot().media.target == target) stopAfterFailure()
            UiResult.Unavailable("输入未被完整接收，正在停止会话以释放按键")
        }
    }

    private fun inputEcho(input: UiInput): String? = when (input) {
        is UiInput.Key -> if (!input.down) null else {
            val key = RemoteKey.entries.firstOrNull { it.name == input.code }
            val modifiers = listOf(RemoteKey.CTRL, RemoteKey.SHIFT, RemoteKey.ALT, RemoteKey.META)
            val held = modifiers.filter { it.name in keys && it != key }
            (held.map(RemoteKey::label) + (key?.label ?: input.code)).joinToString(" + ")
        }
        is UiInput.MouseButton -> if (!input.down) null else when (input.button) {
            "left" -> "鼠标左键"
            "right" -> "鼠标右键"
            "middle" -> "鼠标中键"
            else -> "鼠标侧键"
        }
        is UiInput.Scroll -> when {
            input.vertical > 0 -> "向上滚动"
            input.vertical < 0 -> "向下滚动"
            input.horizontal != 0 -> "横向滚动"
            else -> null
        }
        is UiInput.Text -> "文本".takeIf { input.value.isNotEmpty() }
        UiInput.ReleaseAll, is UiInput.RelativePointer -> null
    }

    private suspend fun request(target: MediaTarget, events: List<JsonObject>) {
        val body = buildJsonObject {
            put("schema_version", 1); put("media_id", JsonPrimitive(target.mediaId)); put("generation", JsonPrimitive(target.generation))
            put("events", JsonArray(events))
        }
        val response = Json.parseToJsonElement(engine.request("media.input", body.toString())).jsonObject
        check(response["schema_version"]?.jsonPrimitive?.intOrNull == 1 &&
            response["accepted_count"]?.jsonPrimitive?.intOrNull == events.size) { "输入批次未被完整接收" }
    }

    private fun events(input: UiInput): List<JsonObject> = when (input) {
        UiInput.ReleaseAll -> listOf(event("release_all"))
        is UiInput.Key -> {
            val key = uiVirtualKey(input.code) ?: throw IllegalArgumentException("unknown key")
            val pressed = if (input.down) keys + input.code else keys - input.code
            val modifiers = (if ("SHIFT" in pressed) 1 else 0) or (if ("CTRL" in pressed) 2 else 0) or
                (if ("ALT" in pressed) 4 else 0) or (if ("META" in pressed) 8 else 0)
            listOf(event("key") {
                put("virtual_key", key.first); put("action", if (input.down) "down" else "up")
                put("modifiers", modifiers); put("extended", key.second); put("non_normalized", false)
            })
        }
        is UiInput.MouseButton -> {
            require(input.button in setOf("left", "middle", "right", "x1", "x2"))
            listOf(event("mouse_button") { put("button", input.button); put("action", if (input.down) "down" else "up") })
        }
        is UiInput.Scroll -> listOf(event("wheel") {
            put("horizontal", input.horizontal.coerceIn(-32768, 32767)); put("vertical", input.vertical.coerceIn(-32768, 32767))
        })
        is UiInput.RelativePointer -> listOf(event("mouse_relative") {
            put("dx", input.dx.coerceIn(-32768, 32767)); put("dy", input.dy.coerceIn(-32768, 32767))
        })
        is UiInput.Text -> uiTextChunks(input.value).map { text -> event("utf8_text") { put("text", text) } }
    }

    private fun event(kind: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("kind", kind); fields() }
}

/** 单包UTF-8不超过512字节，完整保留补充平面字符。 */
internal fun uiTextChunks(value: String): List<String> {
    require('\u0000' !in value)
    val result = mutableListOf<String>()
    val part = StringBuilder()
    var bytes = 0
    var offset = 0
    while (offset < value.length) {
        val length = if (value[offset].isHighSurrogate() && offset + 1 < value.length && value[offset + 1].isLowSurrogate()) 2 else 1
        val next = value.substring(offset, offset + length)
        val count = next.encodeToByteArray(throwOnInvalidSequence = true).size
        if (bytes + count > 512) { result += part.toString(); part.clear(); bytes = 0 }
        part.append(next); bytes += count; offset += length
    }
    if (part.isNotEmpty()) result += part.toString()
    return result
}

internal fun uiVirtualKey(code: String): Pair<Int, Boolean>? {
    val value = when {
        code.length == 1 && code[0] in 'A'..'Z' -> code[0].code
        code.startsWith("DIGIT_") && code.length == 7 && code.last() in '0'..'9' -> code.last().code
        code.startsWith("NUMPAD_") && code.length == 8 && code.last() in '0'..'9' -> 0x60 + code.last().digitToInt()
        code.startsWith("F") && code.drop(1).toIntOrNull()?.let { it in 1..12 } == true -> 0x70 + code.drop(1).toInt() - 1
        else -> virtualKeys[code] ?: return null
    }
    return value to (code in extendedKeys)
}

private val virtualKeys = mapOf(
    "CTRL" to 0xa2, "SHIFT" to 0xa0, "ALT" to 0xa4, "META" to 0x5b,
    "ESCAPE" to 0x1b, "ENTER" to 0x0d, "SPACE" to 0x20, "TAB" to 0x09, "BACKSPACE" to 0x08,
    "CAPS_LOCK" to 0x14, "PRINT_SCREEN" to 0x2c, "SCROLL_LOCK" to 0x91, "PAUSE" to 0x13,
    "INSERT" to 0x2d, "DELETE" to 0x2e, "HOME" to 0x24, "END" to 0x23, "PAGE_UP" to 0x21, "PAGE_DOWN" to 0x22,
    "UP" to 0x26, "DOWN" to 0x28, "LEFT" to 0x25, "RIGHT" to 0x27, "MENU" to 0x5d,
    "MINUS" to 0xbd, "EQUAL" to 0xbb, "LEFT_BRACKET" to 0xdb, "RIGHT_BRACKET" to 0xdd,
    "BACKSLASH" to 0xdc, "SEMICOLON" to 0xba, "QUOTE" to 0xde, "COMMA" to 0xbc,
    "PERIOD" to 0xbe, "SLASH" to 0xbf, "GRAVE" to 0xc0, "NUM_LOCK" to 0x90,
    "NUMPAD_DIVIDE" to 0x6f, "NUMPAD_MULTIPLY" to 0x6a, "NUMPAD_DECIMAL" to 0x6e, "NUMPAD_ENTER" to 0x0d,
)
private val extendedKeys = setOf("META", "MENU", "INSERT", "DELETE", "HOME", "END", "PAGE_UP", "PAGE_DOWN",
    "UP", "DOWN", "LEFT", "RIGHT", "PRINT_SCREEN", "NUM_LOCK", "NUMPAD_DIVIDE", "NUMPAD_ENTER")
