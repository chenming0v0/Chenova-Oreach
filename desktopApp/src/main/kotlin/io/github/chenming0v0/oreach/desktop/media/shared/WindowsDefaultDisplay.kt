// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import kotlinx.serialization.json.*

/** 连接阶段只使用现有输出；原点所在的屏幕优先，否则沿用枚举首屏。 */
internal fun defaultHostDisplayId(capabilities: JsonObject): String {
    val displays = capabilities.getValue("host").jsonObject.getValue("displays").jsonArray.map { it.jsonObject }
    val selected = displays.firstOrNull {
        it["x"]?.jsonPrimitive?.intOrNull == 0 && it["y"]?.jsonPrimitive?.intOrNull == 0
    } ?: displays.firstOrNull() ?: error("capture_unavailable: 没有活动显示输出。")
    return selected.getValue("display_id").jsonPrimitive.content.also {
        check(it.isNotBlank()) { "capture_unavailable: 显示器标识为空。" }
    }
}

internal fun hasNoWindowsDisplay(capabilities: JsonObject): Boolean {
    val host = capabilities["host"] as? JsonObject ?: return false
    val reason = host["reason"] as? JsonObject ?: return false
    return reason["code"] == JsonPrimitive("capture_unavailable") &&
        (host["displays"] as? JsonArray)?.isEmpty() == true
}
