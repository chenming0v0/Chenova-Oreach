// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfficialQrLoginTest {
    @Test fun officialPhoneApprovalAndDesktopClaimHaveSeparateCredentials() = runTest {
        val requestId = "12".repeat(16)
        val secret = "a".repeat(43)
        val phoneToken = "a1_" + "p".repeat(43)
        val desktopToken = "a1_" + "d".repeat(43)
        val origin = "https://official.example"
        val path = "/v0/auth/qr_login"
        val account = """{"account_id":"owner","username":"alice","created_at":1}"""
        var approved = false
        val requests = mutableListOf<String>()
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                assertEquals("backend", operation)
                val input = parseObject(payload)
                assertEquals(origin, input.text("url"))
                val endpoint = assertNotNull(input.text("path"))
                requests += endpoint
                val body = input["body"] as? JsonObject
                return when (endpoint) {
                    path -> {
                        assertEquals("POST", input.text("method"))
                        assertEquals("测试电脑", body?.text("device_name"))
                        assertNull(input["token"])
                        """{"request_id":"$requestId","claim_secret":"$secret","verification_code":"090123","expires_at":180,"poll_interval_seconds":5}"""
                    }
                    "$path/$requestId" -> {
                        assertEquals("GET", input.text("method"))
                        assertEquals(phoneToken, input.text("token"))
                        assertNull(body)
                        """{"request_id":"$requestId","device_name":"测试电脑","verification_code":"090123","expires_at":180,"account":$account}"""
                    }
                    "$path/$requestId/approve" -> {
                        assertEquals(phoneToken, input.text("token"))
                        assertEquals("owner", body?.text("account_id"))
                        assertEquals("090123", body?.text("verification_code"))
                        assertFalse(payload.contains(secret))
                        approved = true
                        """{"state":"approved"}"""
                    }
                    "$path/$requestId/poll" -> {
                        assertNull(input["token"])
                        assertEquals(secret, body?.text("claim_secret"))
                        if (!approved) """{"state":"pending"}""" else
                            """{"state":"complete","login":{"access_token":"$desktopToken","token_type":"Bearer","expires_at":86400,"account":$account}}"""
                    }
                    else -> error("意外的测试路径")
                }
            }
            override fun shutdown() = Unit
        }
        val qr = OfficialQrRemote(BackendClient(engine), ServerProfile("official", "官方", origin))
        val challenge = qr.begin("测试电脑")
        assertEquals("ornova://desktop-login/$requestId", challenge.qrText)
        assertFalse(challenge.toString().contains(secret))
        assertNull(qr.poll(challenge))
        val preview = qr.preview(requestId, phoneToken)
        assertEquals("alice", preview.username)
        assertFalse(approved)
        qr.approve(preview, phoneToken)
        assertTrue(approved)
        assertEquals(desktopToken, qr.poll(challenge)?.text("access_token"))
        assertEquals(listOf(path, "$path/$requestId/poll", "$path/$requestId", "$path/$requestId/approve", "$path/$requestId/poll"), requests)
    }
}
