// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

data class TailnetApprovalState(
    val listening: Boolean = false, val address: String? = null, val stopping: Boolean = false,
    val sessions: List<TailnetMediaSession> = emptyList(), val confirmation: TailnetMediaSession? = null,
    val busy: Boolean = false, val notice: Notice? = null,
)

/** 收件箱查询与明确监听入口；批准始终交给ConnectionStore核对并进入同一个媒体生命周期。 */
class TailnetApprovalStore(private val engine: EnginePort, private val connections: ConnectionStore,
    private val scope: CoroutineScope, private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private val mutable = MutableStateFlow(TailnetApprovalState())
    val state = mutable.asStateFlow()
    private var tunnel = TailscaleState()
    private var generation = 0
    private var operationNotice: Notice? = null

    fun updateTailscale(value: TailscaleState) {
        val changed = tunnel.loggedIn != value.loggedIn || tunnel.loginAt != value.loginAt || tunnel.addresses != value.addresses
        tunnel = value
        if (changed) { generation++; operationNotice = null; mutable.value = TailnetApprovalState() }
    }

    fun refresh() = act(clearFeedback = false) { ticket ->
        val response = call(buildJsonObject { put("op", "sessions") })
        if (ticket != generation) return@act
        if (response.text("source") != "tailscale") throw InputFailure("source_mismatch")
        val entries = (response["sessions"] as? JsonArray ?: throw InputFailure("invalid_response")).map {
            readTailnetMediaSession(it as? JsonObject ?: throw InputFailure("invalid_response"))
        }
        if (entries.map { it.sessionId }.distinct().size != entries.size) throw InputFailure("invalid_response")
        entries.forEach { next -> mutable.value.sessions.firstOrNull { it.sessionId == next.sessionId }?.requireSuccessor(next) }
        val confirmation = mutable.value.confirmation?.takeIf { selected ->
            entries.any { sameDecision(selected, it) && it.canDecide(nowMillis() / 1000) }
        }
        // 旧版引擎未返回监听状态时保留兼容；新版以实际监听线程为准。
        val listening = if ("listening" in response) response.flag("listening") else mutable.value.listening
        val address = if (!listening) null else if ("listening" in response) response.requiredText("address") else mutable.value.address
        mutable.value = mutable.value.copy(sessions = entries, confirmation = confirmation, notice = operationNotice,
            listening = listening, address = address)
    }

    fun listen(port: String = TAILNET_MEDIA_PORT.toString()) = act { ticket ->
        val blocked = if (mutable.value.stopping) Notice("busy", "Tailscale 监听仍在停止，请先重试停止。")
            else connections.tailnetHostNotice()
        if (blocked != null) {
            mutable.value = mutable.value.copy(notice = blocked)
            return@act
        }
        val number = port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: throw InputFailure("invalid_input")
        val response = call(buildJsonObject { put("op", "listen"); put("port", number) })
        if (ticket != generation) return@act
        // 79对已有监听的幂等回包不重复protocol字段。
        if (response.text("source") != "tailscale" || !response.flag("listening") ||
            response.text("protocol")?.let { it != "oreach-tailnet-media/1" } == true) throw InputFailure("invalid_response")
        mutable.value = mutable.value.copy(listening = true, address = response.requiredText("address"))
    }

    fun stop() = act { ticket ->
        mutable.value = mutable.value.copy(stopping = true, confirmation = null)
        if (connections.state.value.activeSource == "tailscale" && connections.state.value.tailnetSession?.terminal == false)
            connections.disconnect()
        val response = call(buildJsonObject { put("op", "stop") })
        if (ticket != generation) return@act
        if (response.text("source") != "tailscale" || !response.flag("stopped")) throw InputFailure("invalid_response")
        mutable.value = mutable.value.copy(listening = false, address = null, stopping = false)
    }

    fun requestApproval(session: TailnetMediaSession) {
        operationNotice = null
        try {
            requireCurrent(session)
            if (!connections.canApproveTailnet()) throw InputFailure("busy")
            mutable.value = mutable.value.copy(confirmation = session, notice = null)
        } catch (error: Exception) { mutable.value = mutable.value.copy(notice = noticeFor(error)) }
    }
    fun cancelApproval() { mutable.value = mutable.value.copy(confirmation = null) }
    fun confirmApproval() {
        val session = mutable.value.confirmation ?: return
        try { requireCurrent(session); connections.acceptTailnet(session)
        } catch (error: Exception) { mutable.value = mutable.value.copy(notice = noticeFor(error))
        } finally { mutable.value = mutable.value.copy(confirmation = null) }
    }

    fun reject(session: TailnetMediaSession) = act { ticket ->
        requireCurrent(session, allowBusy = true)
        val response = readTailnetMediaSession(call(session.decisionPayload(accept = false)))
        if (ticket != generation) return@act
        session.requireSuccessor(response)
        if (response.state != "rejected") throw InputFailure("invalid_response")
        replace(response)
    }

    fun cancel(session: TailnetMediaSession) {
        if (connections.state.value.tailnetSession?.sessionId == session.sessionId) {
            connections.disconnect(); cancelApproval(); return
        }
        act { ticket ->
            val response = readTailnetMediaSession(call(buildJsonObject { put("op", "cancel"); put("session_id", session.sessionId) }))
            if (ticket != generation) return@act
            session.requireSuccessor(response)
            if (!response.terminal) throw InputFailure("invalid_response")
            replace(response)
        }
    }

    private fun requireCurrent(session: TailnetMediaSession, allowBusy: Boolean = false) {
        if (!tunnel.loggedIn || !mutable.value.listening || mutable.value.stopping || (!allowBusy && mutable.value.busy))
            throw InputFailure("permission_denied")
        val current = mutable.value.sessions.firstOrNull { it.sessionId == session.sessionId } ?: throw InputFailure("not_found")
        if (!sameDecision(session, current) || !current.canDecide(nowMillis() / 1000)) throw InputFailure("stale_generation")
    }
    private fun sameDecision(a: TailnetMediaSession, b: TailnetMediaSession): Boolean =
        runCatching { a.requireSameBinding(b) }.isSuccess && a.revision == b.revision && b.state == "pending"

    private fun replace(session: TailnetMediaSession) {
        mutable.value = mutable.value.copy(sessions = mutable.value.sessions.map { if (it.sessionId == session.sessionId) session else it },
            confirmation = mutable.value.confirmation?.takeUnless { it.sessionId == session.sessionId })
    }
    private fun act(clearFeedback: Boolean = true, block: suspend (Int) -> Unit) {
        if (!tunnel.loggedIn || mutable.value.busy) return
        val ticket = generation
        if (clearFeedback) operationNotice = null
        mutable.value = mutable.value.copy(busy = true, notice = if (clearFeedback) null else mutable.value.notice)
        scope.launch {
            try { block(ticket)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (ticket == generation) mutable.value = mutable.value.copy(confirmation = null, notice = noticeFor(error))
            } finally {
                if (ticket == generation) {
                    if (clearFeedback) operationNotice = mutable.value.notice
                    mutable.value = mutable.value.copy(busy = false)
                }
            }
        }
    }
    private suspend fun call(payload: JsonObject) = parseObject(engine.request("tailnet_media", payload.toString()))
}
