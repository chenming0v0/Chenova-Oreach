// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertNull

class ScanPayloadTest {
    private val fingerprint = "abcdef01".repeat(8)

    @Test fun readsActualOnexusCredentialsOutput() {
        val result = parseScanServerCode("服务器 URL: https://HOST.example:443/\r\n证书 DER SHA-256: $fingerprint\r\n")
        assertEquals("https://host.example", result.url)
        assertEquals(fingerprint, result.fingerprint)
        assertEquals("host", result.name)
    }

    @Test fun longAddressKeepsOriginAndUsesFirstLabelAsDefaultName() {
        val longOrigin = "https://oreach-gateway-multiregion-prod.remote-access.control-platform.east.example.invalid:8443"
        val result = parseScanServerCode("服务器 URL: $longOrigin\n证书 DER SHA-256: $fingerprint")
        assertEquals("oreach-gateway-multiregion-prod", result.name)
        assertEquals(longOrigin, result.url)
        assertEquals(fingerprint, result.fingerprint)
    }

    @Test fun publicJsonKeepsNameAndNormalizesCertificateFingerprint() {
        val result = parseScanServerCode("""{"url":"https://relay.example:8443","fingerprint":"${fingerprint.uppercase().chunked(2).joinToString(":")}","name":"家里的服务器"}""")
        assertEquals("家里的服务器", result.name)
        assertEquals(fingerprint, result.fingerprint)
    }

    @Test fun rejectsUnknownOrIncompleteCodesWithoutAuthorization() {
        listOf("", "not a code", "[]", "{}", """{"kind":"desktop","name":"PC"}""",
            """{"url":"https://relay.example"}""",
            """{"url":"https://relay.example","fingerprint":"1234"}""").forEach { value ->
            assertFails { parseScanServerCode(value) }
        }
    }

    @Test fun desktopLoginCodeCarriesOnlyTheOfficialRequestId() {
        val id = "ab".repeat(16)
        val code = "ornova://desktop-login/$id"
        assertEquals(id, assertIs<ScanResult.Desktop>(parseScanResult(code)).code.requestId)
        assertIs<ScanResult.Server>(parseScanResult("服务器 URL: https://host.example\n证书 DER SHA-256: $fingerprint"))
        listOf("$code?origin=https://other.example", "$code/approve", "$code#claim", "https://other.example/$id",
            "ornova://desktop-login/" + "0".repeat(32)).forEach { assertNull(parseScanResult(it)) }
    }

    @Test fun rejectsHttpPathAndCredentialsInUrl() {
        listOf("http://relay.example", "https://relay.example/login", "https://user:secret@relay.example", "https://relay.example:65536").forEach { url ->
            assertFails { parseScanServerCode("""{"url":"$url","fingerprint":"$fingerprint"}""") }
        }
    }
}
