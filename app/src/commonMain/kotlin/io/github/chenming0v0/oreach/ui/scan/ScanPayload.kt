// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.normalizeFingerprint
import io.github.chenming0v0.oreach.domain.normalizeOrigin
import io.github.chenming0v0.oreach.ui.integration.defaultServerName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 扫码输入只含公开服务器配置，账号和授权不从二维码自动导入。 */
data class ScanServerCode(val name: String, val url: String, val fingerprint: String)
data class ScanDesktopCode(val name: String)
sealed interface ScanResult {
    data class Server(val code: ScanServerCode) : ScanResult
    data class Desktop(val code: ScanDesktopCode) : ScanResult
}

typealias ScanCameraContent = @Composable (Modifier, (String) -> Unit, (String?) -> Unit) -> Unit
val LocalScanCamera = staticCompositionLocalOf<ScanCameraContent?> { null }

/** 接受部署端 credentials 的原始两行输出或相同公开字段的 JSON。 */
fun parseScanServerCode(raw: String): ScanServerCode {
    val input = raw.trim()
    val fields = if (input.startsWith("{")) {
        val obj = Json.parseToJsonElement(input) as? JsonObject
            ?: throw IllegalArgumentException("二维码不是服务器凭证")
        fun value(key: String): String = (obj[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        Triple(value("url"), value("fingerprint"), value("name"))
    } else {
        fun value(prefix: String): String = input.lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim().orEmpty()
        Triple(value("服务器 URL:"), value("证书 DER SHA-256:"), "")
    }
    val url = normalizeOrigin(fields.first)
    val fingerprint = normalizeFingerprint(fields.second)
    require(fingerprint.isNotEmpty()) { "服务器凭证缺少证书 SHA-256 指纹" }
    return ScanServerCode(fields.third.trim().ifEmpty { defaultServerName(url) }, url, fingerprint)
}
