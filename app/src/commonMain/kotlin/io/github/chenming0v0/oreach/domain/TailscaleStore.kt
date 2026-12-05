// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CancellationException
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
    fun refresh() = snapshotOperation("snapshot")
    fun loginInteractive() = snapshotOperation("login_interactive")
    fun loginAuthKey(key: String) = snapshotOperation("login_auth_key") {
        if (key.isBlank()) throw InputFailure("invalid_input")
        put("auth_key", key.trim())
    }
    fun logout() = snapshotOperation("logout")

    fun ping(peerId: String, ip: String? = null, timeoutMs: Int = 10_000) = act(invalidateIdentity = false) {
        if (!mutable.value.loggedIn || mutable.value.peers.none { it.id == peerId && it.online }) throw InputFailure("route_unavailable")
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

    private fun snapshotOperation(op: String, fields: JsonObjectBuilder.() -> Unit = {}) = act {
        val reply = try { call(op, fields)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (op == "initialize" && noticeFor(error).code == "invalid_state") call("snapshot") else throw error
        }
        mutable.value = readTailscale(reply, mutable.value, nowMillis())
        if (op == "logout" && mutable.value.loggedIn) throw InputFailure("invalid_response")
    }

    private suspend fun call(op: String, fields: JsonObjectBuilder.() -> Unit = {}) = parseObject(engine.request("tailscale", buildJsonObject {
        put("op", op); fields()
    }.toString()))

    private fun act(invalidateIdentity: Boolean = true, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, notice = null)
        scope.launch {
            try { block()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                val base = noticeFor(error)
                val notice = when (base.code) {
                    "permission_denied" -> Notice(base.code, "内置 Tailscale 尚未由平台配置可信原生库与身份目录。")
                    "unsupported" -> Notice(base.code, "内置 Tailscale 尚未初始化，请先初始化；如仍失败，请检查平台组件装配。")
                    "network_not_initialized" -> Notice(base.code, "平台尚未提供 Android 真实网卡快照。")
                    else -> base
                }
                mutable.value = if (invalidateIdentity) mutable.value.copy(loggedIn = false, peers = emptyList(), loginUrl = null, notice = notice)
                    else mutable.value.copy(notice = notice)
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }
}
