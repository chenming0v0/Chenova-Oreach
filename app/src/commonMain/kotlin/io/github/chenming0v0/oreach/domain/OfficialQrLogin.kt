// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val requestIdPattern = Regex("[0-9a-f]{32}")
private val claimPattern = Regex("[A-Za-z0-9_-]{43}")
private val verificationPattern = Regex("[0-9]{6}")
private const val QR_PREFIX = "ornova://desktop-login/"
private const val QR_PATH = "/v0/auth/qr_login"

internal fun isOfficialQrRequestId(value: String): Boolean =
    requestIdPattern.matches(value) && value.any { it != '0' }

internal fun officialQrRequestId(raw: String): String? {
    val value = raw.trim()
    if (!value.startsWith(QR_PREFIX)) return null
    return value.removePrefix(QR_PREFIX).takeIf(::isOfficialQrRequestId)
}

internal class OfficialQrChallenge(
    val requestId: String,
    private val claimSecret: String,
    val verificationCode: String,
    val expiresAt: Long,
    val pollSeconds: Long,
) {
    val qrText: String get() = QR_PREFIX + requestId
    fun claimBody(): JsonObject = buildJsonObject { put("claim_secret", claimSecret) }
}

internal data class OfficialQrPreview(
    val requestId: String,
    val deviceName: String,
    val verificationCode: String,
    val accountId: String,
    val username: String,
    val expiresAt: Long,
)

internal class OfficialQrRemote(private val backend: BackendClient, configured: ServerProfile?) {
    private val official = configured?.copy(source = IdentitySource.Official)
    fun profile(): ServerProfile = official ?: throw InputFailure("qr_unavailable")

    suspend fun begin(deviceName: String): OfficialQrChallenge {
        val response = backend.request(profile(), "POST", QR_PATH, body = buildJsonObject { put("device_name", deviceName) })
        val id = response.requiredText("request_id").takeIf(::isOfficialQrRequestId) ?: invalidResponse()
        val secret = response.requiredText("claim_secret").takeIf(claimPattern::matches) ?: invalidResponse()
        val interval = response.integer("poll_interval_seconds")?.takeIf { it in 5L..30L } ?: invalidResponse()
        return OfficialQrChallenge(id, secret, code(response), expiry(response), interval)
    }

    suspend fun preview(requestId: String, token: String): OfficialQrPreview {
        val response = backend.request(profile(), "GET", path(requestId), token = token)
        if (response.requiredText("request_id") != requestId) invalidResponse()
        val account = response["account"] as? JsonObject ?: invalidResponse()
        return OfficialQrPreview(requestId, response.requiredText("device_name"), code(response),
            account.requiredText("account_id"), account.requiredText("username"), expiry(response))
    }

    suspend fun approve(preview: OfficialQrPreview, token: String) {
        val response = backend.request(profile(), "POST", path(preview.requestId) + "/approve", token = token,
            body = buildJsonObject {
                put("account_id", preview.accountId)
                put("verification_code", preview.verificationCode)
            })
        if (response.text("state") != "approved") invalidResponse()
    }

    suspend fun poll(challenge: OfficialQrChallenge): JsonObject? {
        val response = backend.request(profile(), "POST", path(challenge.requestId) + "/poll", body = challenge.claimBody(), persistentSession = true)
        return when (response.text("state")) {
            "pending" -> null
            "complete" -> (response["login"] as? JsonObject ?: invalidResponse()).also {
                if (!it.requiredText("access_token").startsWith("a1_")) invalidResponse()
            }
            else -> invalidResponse()
        }
    }

    suspend fun cancel(challenge: OfficialQrChallenge) {
        backend.request(profile(), "POST", path(challenge.requestId) + "/cancel", body = challenge.claimBody())
    }

    private fun code(response: JsonObject): String =
        response.requiredText("verification_code").takeIf(verificationPattern::matches) ?: invalidResponse()

    private fun expiry(response: JsonObject): Long = response.integer("expires_at") ?: invalidResponse()

    private fun path(requestId: String): String {
        if (!isOfficialQrRequestId(requestId)) throw InputFailure("invalid_input")
        return "$QR_PATH/$requestId"
    }

    private fun invalidResponse(): Nothing = throw InputFailure("invalid_response")
}
