// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

class TailscaleStore(private val engine: EnginePort, private val scope: CoroutineScope,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private val mutable = MutableStateFlow(TailscaleState())
    val state = mutable.asStateFlow()

    fun initialize() = snapshotOperation("initialize")
    fun refresh(forceProbe: Boolean = true) = snapshotOperation(if (forceProbe) "refresh" else "snapshot")
    fun loginInteractive() = snapshotOperation("login_interactive")
    fun loginAuthKey(key: String) = snapshotOperation("login_auth_key") {
        if (key.isBlank()) throw InputFailure("invalid_input")
        put("auth_key", key.trim())
    }
    fun logout() = snapshotOperation("logout")
    fun renameSelf(hostname: String) = snapshotOperation("rename") {
        val name = tailscaleHostname(hostname)
        if (name.isBlank()) throw InputFailure("invalid_input")
        put("hostname", name)
    }

    fun ping(peerId: String, ip: String? = null, timeoutMs: Int = 10_000) = act() {
        if (!mutable.value.ready || mutable.value.peers.none { it.id == peerId && it.online }) throw InputFailure("route_unavailable")
        val response = try { call("ping") {
            put("peer_id", peerId); put("timeout_ms", timeoutMs); ip?.let { put("ip", it) }
        }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            mutable.value = mutable.value.copy(peers = mutable.value.peers.map {
                if (it.id == peerId) it.copy(path = "unknown", targetIp = ip,
                    latency = LatencySample(LatencyTarget.Device, peerId, nowMillis(), reachable = false)) else it
            })
            throw error
        }
        val sample = readMeasurement(response, LatencyTarget.Device, peerId)
        mutable.value = mutable.value.copy(peers = mutable.value.peers.map {
            if (it.id == peerId) it.copy(latency = sample, path = response.requiredText("path"), targetIp = response.text("target_ip")) else it
        })
    }

    private fun snapshotOperation(op: String, fields: JsonObjectBuilder.() -> Unit = {}) = act(op) {
        val reply = try { call(op, fields)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (op == "initialize" && noticeFor(error).code == "invalid_state") call("snapshot") else throw error
        }
        if (op == "logout" && reply.flag("logged_in")) throw InputFailure("invalid_response")
        val previous = if (op == "logout") TailscaleState() else mutable.value
        val snapshot = readTailscale(reply, previous, nowMillis())
        mutable.value = if (op == "logout") snapshot.copy(reconnecting = false, loginUrl = null) else snapshot
    }

    private suspend fun call(op: String, fields: JsonObjectBuilder.() -> Unit = {}) = parseObject(engine.request("tailscale", buildJsonObject {
        put("op", op); fields()
    }.toString()))

    private fun act(op: String? = null, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, notice = null,
            reconnecting = mutable.value.reconnecting || (op == "initialize" && !mutable.value.initialized))
        scope.launch {
            try { block()
            } catch (error: Exception) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                val base = if (error is TimeoutCancellationException) noticeForCode("timeout") else noticeFor(error)
                val notice = when (base.code) {
                    "permission_denied" -> Notice(base.code, "内置 Tailscale 尚未由平台配置可信原生库与身份目录。")
                    "unsupported" -> Notice(base.code, "内置 Tailscale 尚未初始化，请先初始化；如仍失败，请检查平台组件装配。")
                    "network_not_initialized" -> Notice(base.code, "平台尚未提供 Android 真实网卡快照。")
                    else -> base
                }
                val snapshotRead = op == "snapshot" || op == "refresh"
                val lostRuntime = snapshotRead && base.code == "unsupported"
                mutable.value = mutable.value.copy(notice = notice,
                    initialized = mutable.value.initialized && !lostRuntime,
                    reconnecting = mutable.value.reconnecting || snapshotRead || op == "initialize" || op == "logout")
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }
}
