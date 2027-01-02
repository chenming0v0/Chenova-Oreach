// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.permissions

import java.net.InetAddress
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 在原生 socket 调用前判断局域网访问；域名解析始终放在后台。 */
internal suspend fun requiresLocalNetwork(operation: String, payload: String): Boolean {
    if (operation in setOf("listen", "connect", "probe")) return true
    if (operation == "control_plane" || operation == "tailnet_media") {
        // 只在用户主动连接时前置媒体权限，自动接入仍由 holdMedia 核验，不主动弹窗。
        val request = try { Json.parseToJsonElement(payload).jsonObject }
            catch (_: IllegalArgumentException) { return false }
        return when ((request["op"] as? JsonPrimitive)?.content) {
            "accept" -> request["user_confirmed"] == JsonPrimitive(true)
            "assist" -> operation == "control_plane"
            else -> false
        }
    }
    if (operation != "backend") return false
    val host = try {
        val url = Json.parseToJsonElement(payload).jsonObject["url"]?.jsonPrimitive?.content
        URI(url ?: return false).host?.removeSurrounding("[", "]") ?: return false
    } catch (_: Exception) { return false }
    if (host.equals("localhost", ignoreCase = true)) return false
    // mDNS 和无域后缀主机在查询之前就需要局域网授权。
    if (host.endsWith(".local", ignoreCase = true) || (!host.contains('.') && !host.contains(':'))) return true
    return withContext(Dispatchers.IO) {
        try {
            InetAddress.getAllByName(host).any { address ->
                val bytes = address.address
                !address.isLoopbackAddress && (address.isSiteLocalAddress || address.isLinkLocalAddress ||
                    address.isMulticastAddress || (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc))
            }
        } catch (_: java.net.UnknownHostException) {
            // 解析失败由 Rust 后端请求给出真实网络错误。
            false
        }
    }
}
