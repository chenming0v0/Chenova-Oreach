// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import java.util.ArrayDeque
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.swing.Swing
import kotlinx.serialization.json.*
import kotlin.math.min

internal class DesktopInputQueue(
    private val mediaId: ULong,
    private val generation: ULong,
    private val send: suspend (String) -> Unit,
    private val onFailure: (Throwable) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val pending = ArrayDeque<JsonObject>()
    private var accepting = true
    private var releasePending = false
    private val worker = scope.launch { for (ignored in wake) drain() }
    init { require(mediaId != 0uL && generation != 0uL) }

    fun enqueue(value: JsonObject) {
        synchronized(pending) {
            if (!accepting) return
            val kind = value.getValue("kind").jsonPrimitive.content
            if (kind == "mouse_absolute" && pending.peekLast()?.get("kind")?.jsonPrimitive?.content == kind) pending.removeLast()
            if (pending.size >= 128) {
                pending.clear()
                releasePending = true
                accepting = false
                java.awt.EventQueue.invokeLater { onFailure(IllegalStateException("输入队列拥塞，正在释放按键")) }
            } else pending.addLast(value)
        }
        wake.trySend(Unit)
    }
    private suspend fun drain() {
        while (true) {
            val batch = synchronized(pending) {
                buildList {
                    repeat(min(32, pending.size)) { add(pending.removeFirst()) }
                    if (isEmpty() && releasePending) {
                        releasePending = false
                        add(buildJsonObject { put("kind", "release_all") })
                    }
                }
            }
            if (batch.isEmpty()) return
            val json = buildJsonObject {
                put("schema_version", 1)
                put("media_id", Json.parseToJsonElement(mediaId.toString()))
                put("generation", Json.parseToJsonElement(generation.toString()))
                put("events", JsonArray(batch))
            }.toString()
            try { send(json) } catch (failure: Throwable) {
                synchronized(pending) { accepting = false; pending.clear(); releasePending = true }
                withContext(Dispatchers.Swing) { onFailure(failure) }
                return
            }
        }
    }
    fun stopAccepting() {
        synchronized(pending) { accepting = false; releasePending = true }
        wake.trySend(Unit)
    }
    suspend fun drainAndRelease() {
        wake.close()
        worker.join()
        drain()
        synchronized(pending) { check(!releasePending) { "输入释放失败，后端 stop 必须完成释放" } }
    }
    fun close() { scope.cancel() }
}
