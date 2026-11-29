// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import io.github.chenming0v0.oreach.ffi.PlatformMediaSecrets
import io.github.chenming0v0.oreach.ffi.EngineException
import java.util.Base64

/** 二进制证书交现有DPAPI；可信Rust按profile或Tailnet登录身份隔离配对材料。 */
internal class DesktopMediaSecrets(private val store: DpapiSecretStore) : PlatformMediaSecrets {
    private fun checked(key: String): String {
        val original = key.split('/')
        val parts = if (original.firstOrNull() in setOf("profile", "tailnet")) {
            require(original.size == 6 && original[1].matches(Regex("[A-Za-z0-9_-]+")))
            require(Base64.getUrlDecoder().decode(original[1]).isNotEmpty())
            original.drop(2)
        } else original
        require(parts.size == 4 && parts[0] == "gamestream" && parts[1] == "v1" && parts[2].isNotBlank())
        require(parts[3] in setOf("client_unique_id", "client_certificate_pem", "client_private_key_pem", "server_certificate_der"))
        return key
    }
    private fun <T> stored(body: () -> T): T = try { body() } catch (_: Exception) {
        throw EngineException.Failure("io", "无法读写当前用户的配对安全存储。")
    }
    override fun read(key: String): ByteArray? = stored {
        store.read(checked(key))?.let { Base64.getDecoder().decode(it) }
    }
    override fun write(key: String, value: ByteArray) = stored {
        try { store.write(checked(key), Base64.getEncoder().encodeToString(value)) } finally { value.fill(0) }
    }
    override fun remove(key: String) = stored { store.delete(checked(key)) }
}
