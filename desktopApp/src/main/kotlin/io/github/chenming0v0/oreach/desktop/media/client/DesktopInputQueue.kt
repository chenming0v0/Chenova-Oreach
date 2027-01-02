// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import io.github.chenming0v0.oreach.domain.InputPauseToken
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.MediaTarget
import java.util.ArrayDeque
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.swing.Swing
import kotlinx.serialization.json.*

internal class DesktopInputQueue(
    mediaId: ULong,
    generation: ULong,
    private val send: suspend (String) -> Unit,
    private val onFailure: (Throwable) -> Unit,
    private val inputBarrier: MediaInputBarrier? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val failureDispatcher: CoroutineDispatcher = Dispatchers.Swing,
) {
    private data class Entry(val event: JsonObject, val token: InputPauseToken?)
    private val target = MediaTarget(mediaId, generation)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val pending = ArrayDeque<Entry>()
    private var accepting = true
    private var releasePending = false
    private val worker = scope.launch { for (ignored in wake) drain() }
    init { require(mediaId != 0uL && generation != 0uL) }

    fun enqueue(value: JsonObject) {
        synchronized(pending) {
            if (!accepting) return
            val kind = value.getValue("kind").jsonPrimitive.content
            // 失焦释放也属于入队代次；暂停期间由controller释放，停止另走内部释放。
            val token = if (inputBarrier != null) inputBarrier.capture(target) ?: return else null
            val last = pending.peekLast()
            if ((kind == "mouse_absolute" || kind == "mouse_virtual") && last?.token == token &&
                last?.event?.get("kind")?.jsonPrimitive?.content == kind) pending.removeLast()
            if (pending.size >= 128) {
                pending.removeIf { entry ->
                    val entryKind = entry.event["kind"]?.jsonPrimitive?.content
                    entryKind == "mouse_absolute" || entryKind == "mouse_virtual" || entryKind == "mouse_relative"
                }
                if (pending.size >= 128) {
                    if (kind == "mouse_absolute" || kind == "mouse_virtual" || kind == "mouse_relative") return
                    pending.pollFirst()
                }
            }
            pending.addLast(Entry(value, token))
        }
        wake.trySend(Unit)
    }
    private suspend fun drain() {
        while (true) {
            val batch = synchronized(pending) {
                buildList {
                    val token = pending.peekFirst()?.token
                    while (size < 32 && pending.isNotEmpty() && pending.peekFirst().token == token) {
                        add(pending.removeFirst())
                    }
                    if (isEmpty() && releasePending) {
                        releasePending = false
                        // 最终释放固定原目标，即使owner已退休也交由原停止链清理。
                        add(Entry(buildJsonObject { put("kind", "release_all") }, null))
                    }
                }
            }
            if (batch.isEmpty()) return
            val json = buildJsonObject {
                put("schema_version", 1)
                put("media_id", Json.parseToJsonElement(target.mediaId.toString()))
                put("generation", Json.parseToJsonElement(target.generation.toString()))
                put("events", JsonArray(batch.map { it.event }))
            }.toString()
            try {
                val token = batch.first().token
                if (token == null) send(json)
                else requireNotNull(inputBarrier).send(token) { send(json) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                synchronized(pending) { accepting = false; pending.clear(); releasePending = true }
                withContext(failureDispatcher) { onFailure(failure) }
                return
            }
        }
    }
    fun stopAccepting() {
        synchronized(pending) { if (accepting) { accepting = false; releasePending = true } }
        wake.trySend(Unit)
    }
    suspend fun drainAndRelease() {
        stopAccepting()
        wake.close()
        worker.join()
        drain()
        synchronized(pending) { check(!releasePending) { "输入释放失败，后端 stop 必须完成释放" } }
    }
    fun close() { scope.cancel() }
}
