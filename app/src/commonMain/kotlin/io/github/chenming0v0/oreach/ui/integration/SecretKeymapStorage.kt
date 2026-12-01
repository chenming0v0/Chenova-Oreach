// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.ui.keymap.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** 完整方案以一条版本化记录持久化；解析失败交给界面重试，不覆盖原记录。 */
class SecretKeymapStorage(private val secrets: SecretStore) : KeymapStorage {
    override suspend fun load(profileId: String): KeymapProfile? = withContext(Dispatchers.Default) {
        secrets.read(key(profileId))?.let(::decodeKeymap)
    }
    override suspend fun save(profileId: String, profile: KeymapProfile) = withContext(Dispatchers.Default) {
        secrets.write(key(profileId), encodeKeymap(profile))
    }
    private fun key(id: String): String { require(id.isNotBlank()); return "ui-keymap-v1-$id" }
}
internal fun encodeKeymap(profile: KeymapProfile): String = buildJsonObject {
    put("version", 1); put("name", profile.name); put("alpha", profile.alpha); put("scale", profile.scale)
    put("sensitivity", profile.sensitivity); put("pinchZoom", profile.pinchZoom); put("vibrate", profile.vibrate)
    put("keys", JsonArray(profile.keys.map { key -> buildJsonObject {
        put("id", key.id); put("type", key.type.name); put("label", key.label)
        put("icon", key.icon?.let(::JsonPrimitive) ?: JsonNull); put("x", key.x); put("y", key.y)
    } }))
    put("view3d", buildJsonObject { with(profile.view3d) {
        put("on", on); put("mode", mode); put("area", area); put("x", x); put("y", y); put("autoHide", autoHide); put("noTap", noTap)
    } })
}.toString()
internal fun decodeKeymap(raw: String): KeymapProfile {
    val value = Json.parseToJsonElement(raw).jsonObject
    require(value.getValue("version").jsonPrimitive.int == 1) { "键位记录版本不支持" }
    val view = value.getValue("view3d").jsonObject
    val keys = value.getValue("keys").jsonArray.map { entry ->
        val key = entry.jsonObject
        KeymapKey(key.getValue("id").jsonPrimitive.int, KeymapKeyType.valueOf(key.getValue("type").jsonPrimitive.content),
            key.getValue("label").jsonPrimitive.content, key["icon"]?.jsonPrimitive?.contentOrNull,
            key.getValue("x").jsonPrimitive.float, key.getValue("y").jsonPrimitive.float)
    }
    require(keys.map { it.id }.distinct().size == keys.size && keys.all { it.x.isFinite() && it.y.isFinite() }) { "键位记录无效" }
    return KeymapProfile(value.getValue("name").jsonPrimitive.content, keys,
        value.getValue("alpha").jsonPrimitive.int, value.getValue("scale").jsonPrimitive.int,
        value.getValue("sensitivity").jsonPrimitive.int, value.getValue("pinchZoom").jsonPrimitive.boolean,
        value.getValue("vibrate").jsonPrimitive.boolean, Keymap3D(view.getValue("on").jsonPrimitive.boolean,
            view.getValue("mode").jsonPrimitive.content, view.getValue("area").jsonPrimitive.content,
            view.getValue("x").jsonPrimitive.int, view.getValue("y").jsonPrimitive.int,
            view.getValue("autoHide").jsonPrimitive.boolean, view.getValue("noTap").jsonPrimitive.boolean))
}
