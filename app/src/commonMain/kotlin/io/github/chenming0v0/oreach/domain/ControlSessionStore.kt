// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import kotlin.time.Clock

data class ApprovalState(val confirmation: ControlSession? = null, val busy: Boolean = false, val notice: Notice? = null)

class ControlSessionStore(engine: EnginePort, private val connections: ConnectionStore, private val scope: CoroutineScope,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private val client = ControlPlaneClient(engine)
    private var account = AccountState()
    private val mutable = MutableStateFlow(ApprovalState())
    val state = mutable.asStateFlow()

    fun updateAccount(value: AccountState) {
        account = value
        val pending = mutable.value.confirmation ?: return
        if (runCatching { requireCurrent(pending, decision = true) }.isFailure) {
            mutable.value = mutable.value.copy(confirmation = null, notice = noticeForCode("state_conflict"))
        }
    }

    fun requestApproval(session: ControlSession) {
        try {
            val profile = requireCurrent(session, decision = true)
            if (!profile.listeningAt(nowMillis() / 1000)) throw InputFailure("permission_denied")
            if (session.grant != "diagnostic_echo" || session.wireVersion != "ornova/0.2") throw InputFailure("unsupported")
            mutable.value = mutable.value.copy(confirmation = session, notice = null)
        } catch (error: Exception) { mutable.value = mutable.value.copy(notice = noticeFor(error)) }
    }

    fun cancelApproval() { mutable.value = mutable.value.copy(confirmation = null) }

    fun confirmApproval() {
        val session = mutable.value.confirmation ?: return
        try {
            val profile = requireCurrent(session, decision = true)
            if (!profile.listeningAt(nowMillis() / 1000)) throw InputFailure("permission_denied")
            connections.acceptControl(profile, session)
            mutable.value = mutable.value.copy(confirmation = null)
        } catch (error: Exception) { mutable.value = mutable.value.copy(confirmation = null, notice = noticeFor(error)) }
    }

    fun reject(session: ControlSession) = act {
        requireCurrent(session, decision = true)
        client.request("reject", session.profileId) {
            put("session_id", session.id); put("expected_revision", session.revision); put("idempotency_key", decisionKey())
        }
    }

    fun close(session: ControlSession) = act {
        requireCurrent(session)
        client.request("close", session.profileId) { put("session_id", session.id); put("reason", "user_cancelled") }
    }

    private fun requireCurrent(session: ControlSession, decision: Boolean = false): ControlProfile {
        val profile = account.controls[session.profileId] ?: throw InputFailure("unauthorized")
        if (account.identities.none { it.id == session.profileId && it.validAt(nowMillis() / 1000) }) throw InputFailure("unauthorized")
        profile.requireSession(session, nowMillis() / 1000, decision)
        return profile
    }

    private fun act(block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, notice = null)
        scope.launch {
            try { block()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { mutable.value = mutable.value.copy(notice = noticeFor(error))
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }
}
