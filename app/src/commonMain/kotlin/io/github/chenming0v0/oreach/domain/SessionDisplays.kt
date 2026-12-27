// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.*

data class SessionDisplay(val id: String, val name: String, val width: Int, val height: Int)

data class SessionDisplays(
    val displays: List<SessionDisplay>,
    val active: SessionDisplay,
    val superScreenAvailable: Boolean,
    val superScreenActive: Boolean,
) {
    val selectedId: String get() = if (superScreenActive) SuperScreenId else active.id

    fun canSelect(id: String): Boolean = id != selectedId &&
        if (id == SuperScreenId) superScreenAvailable else displays.any { it.id == id }

    companion object {
        const val SuperScreenId = "super_screen"

        internal fun parse(raw: String): SessionDisplays? {
            val value = Json.parseToJsonElement(raw)
            if (value == JsonNull) return null
            val catalog = value.jsonObject
            fun display(objectValue: JsonObject) = SessionDisplay(
                objectValue.getValue("display_id").jsonPrimitive.content,
                objectValue.getValue("name").jsonPrimitive.content,
                objectValue.getValue("width").jsonPrimitive.int,
                objectValue.getValue("height").jsonPrimitive.int,
            ).also { require(it.id.isNotBlank() && it.width in 1..32767 && it.height in 1..32767) }
            return SessionDisplays(
                catalog.getValue("displays").jsonArray.map { display(it.jsonObject) },
                display(catalog.getValue("active_display").jsonObject),
                catalog.getValue("super_screen_available").jsonPrimitive.boolean,
                catalog.getValue("super_screen_active").jsonPrimitive.boolean,
            )
        }
    }
}
