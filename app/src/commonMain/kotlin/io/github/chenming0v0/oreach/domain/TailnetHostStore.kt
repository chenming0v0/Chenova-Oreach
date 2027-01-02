// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class TailnetHostState(
    val listening: Boolean = false,
    val address: String? = null,
    val sessions: List<TailnetMediaSession> = emptyList(),
    val notice: Notice? = null,
)

/** 仅为此登录节点管理同账号监听；实际来访身份由原生引擎核验。 */
internal class TailnetHostStore(private val engine: EnginePort) {
    var state = TailnetHostState()
        private set

    suspend fun synchronize(loggedIn: Boolean, hostAvailable: Boolean) {
        if (!loggedIn) {
            state = TailnetHostState()
            return
        }
        if (!hostAvailable) {
            try {
                request("""{"op":"listen","same_account_only":true,"identity_only":true}""")
                state = TailnetHostState()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { state = TailnetHostState(notice = noticeFor(error)) }
            return
        }
        try {
            if (!state.listening) {
                val listening = request("""{"op":"listen","same_account_only":true}""")
                if (!listening.flag("listening")) throw InputFailure("invalid_response")
                state = TailnetHostState(listening = true, address = listening.requiredText("address"))
            }
            val reply = request("""{"op":"sessions"}""")
            val sessions = (reply["sessions"] as? JsonArray ?: throw InputFailure("invalid_response")).map {
                readTailnetMediaSession(it as? JsonObject ?: throw InputFailure("invalid_response"))
            }
            val listening = if ("listening" in reply) reply.flag("listening") else state.listening
            val address = if (listening) reply.text("address") ?: state.address else null
            state = TailnetHostState(listening, address, sessions)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) { state = TailnetHostState(notice = noticeFor(error)) }
    }

    private suspend fun request(payload: String): JsonObject = parseObject(engine.request("tailnet_media", payload)).also {
        if (it.text("source") != "tailscale") throw InputFailure("source_mismatch")
    }
}
