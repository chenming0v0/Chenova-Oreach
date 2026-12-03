// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.normalizeFingerprint
import io.github.chenming0v0.oreach.domain.normalizeOrigin
import io.github.chenming0v0.oreach.domain.officialQrRequestId
import io.github.chenming0v0.oreach.ui.integration.defaultServerName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 服务器配置与电脑请求都只含可公开的识别信息，由用户另行确认。 */
data class ScanServerCode(val name: String, val url: String, val fingerprint: String)
data class ScanDesktopCode(val requestId: String)
data class ScanDesktopPreview(val deviceName: String, val username: String, val verificationCode: String)

fun parseScanResult(raw: String): ScanResult? {
    officialQrRequestId(raw)?.let { return ScanResult.Desktop(ScanDesktopCode(it)) }
    return runCatching { ScanResult.Server(parseScanServerCode(raw)) }.getOrNull()
}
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
