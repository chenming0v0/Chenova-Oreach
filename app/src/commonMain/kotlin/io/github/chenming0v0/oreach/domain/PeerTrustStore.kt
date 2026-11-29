// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 只接收引擎完成认证后的长期公钥，邀请中的自报身份不参与信任查找。 */
internal class PeerTrustStore(private val secrets: SecretStore, private val dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    // 页面重建不会结束 Application 的会话；按应用安全存储实例保留其设备上下文。
    // 此表只在界面协程访问，不保存邀请、私钥，也不持有引擎或协程资源。
    var activeAttempt: PeerAttempt?
        get() = activeAttempts[secrets]
        set(value) { if (value == null) activeAttempts.remove(secrets) else activeAttempts[secrets] = value }

    suspend fun read(device: SavedDevice): String? = withContext(dispatcher) {
        secrets.read(storageKey(device))?.also { requirePeerPublicKey(it) }
    }

    suspend fun remember(peer: AuthenticatedPeer) = withContext(dispatcher) {
        val key = storageKey(peer.device)
        val previous = secrets.read(key)
        if (previous != peer.replacesPublicKey && previous != peer.publicKey) throw InputFailure("identity_changed")
        requirePeerPublicKey(peer.publicKey)
        coroutineContext.ensureActive()
        secrets.write(key, peer.publicKey)
    }

    private fun storageKey(device: SavedDevice): String = "peer-trust-v1:${device.trustKey}"

    private companion object {
        val activeAttempts = mutableMapOf<SecretStore, PeerAttempt>()
    }
}

data class AuthenticatedPeer(
    val device: SavedDevice,
    val deviceId: String,
    val publicKey: String,
    val sessionId: String,
    val remembered: Boolean = false,
    val replacesPublicKey: String? = null,
)

data class PairingConflict(val device: SavedDevice, val publicKey: String)

internal data class PeerAttempt(
    val device: SavedDevice?,
    val expectedPublicKey: String?,
    val replacesPublicKey: String? = null,
    val confirmedPublicKey: String? = null,
    val expectedSessionId: String? = null,
    val expectedProfileId: String? = null,
    val purpose: SessionPurpose = SessionPurpose.Diagnostic,
    val mediaRole: MediaRole? = null,
) {
    fun payload(base: JsonObject): JsonObject = buildJsonObject {
        base.forEach { (key, value) -> put(key, value) }
        expectedPublicKey?.let { put("expected_peer_public_key", it) }
    }
}

/** 32 字节公钥的规范无填充 base64url：末尾两位必须为零。 */
internal fun requirePeerPublicKey(value: String): String {
    if (!Regex("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]").matches(value)) throw InputFailure("invalid_response")
    return value
}

internal fun readAuthenticatedPeer(json: JsonObject): AuthenticatedPeer {
    if (json.requiredText("status") !in listOf("connected", "media_authorized") || json.requiredText("protocol") != "ornova/0.2" ||
        json.requiredText("transport") != "quic-v1") throw InputFailure("invalid_response")
    val id = json.requiredText("peer_device_id")
    return AuthenticatedPeer(SavedDevice(id, id), id, requirePeerPublicKey(json.requiredText("peer_public_key")), json.requiredText("session_id"))
}
