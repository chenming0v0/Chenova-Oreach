// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.util.Base64
import io.github.chenming0v0.oreach.ffi.Engine
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 真实引擎的透明 UDP 转发器：首包由测试放行，不解析或替换握手及密文。 */
internal class HeldUdpPeer : AutoCloseable {
    private val host = Engine(null)
    private val relay = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    private val stopped = AtomicBoolean(false)
    private val release = CountDownLatch(1)
    private val failure = AtomicReference<Throwable?>(null)
    val entered = CompletableDeferred<Unit>()
    val invite: String
    private val worker: Thread

    init {
        try {
            val offer = Json.parseToJsonElement(host.request("listen",
                """{"bind_addr":"127.0.0.1:0","advertise_addr":"127.0.0.1"}""")).jsonObject
            val address = offer.getValue("address").jsonPrimitive.content
            val target = InetSocketAddress("127.0.0.1", address.substringAfterLast(':').toInt())
            val original = offer.getValue("invite").jsonPrimitive.content
            val document = Json.parseToJsonElement(String(Base64.decode(original.substringAfter('#'), Base64.URL_SAFE),
                Charsets.UTF_8)).jsonObject
            val candidate = document.getValue("candidates").jsonArray.single().jsonObject
            val routed = JsonObject(document + ("candidates" to JsonArray(listOf(JsonObject(candidate +
                ("port" to JsonPrimitive(relay.localPort)))))))
            invite = original.substringBefore('#') + "#" + Base64.encodeToString(routed.toString().toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            relay.soTimeout = 100
            worker = thread(name = "held-udp-peer") {
                try {
                    var client: SocketAddress? = null
                    while (!stopped.get()) {
                        val packet = DatagramPacket(ByteArray(65535), 65535)
                        try { relay.receive(packet) } catch (_: SocketTimeoutException) { continue }
                        val destination = if (packet.socketAddress == target) {
                            checkNotNull(client)
                        } else {
                            client = packet.socketAddress
                            if (!entered.isCompleted) {
                                entered.complete(Unit)
                                check(release.await(10, TimeUnit.SECONDS)) { "测试没有放行握手" }
                            }
                            target
                        }
                        relay.send(DatagramPacket(packet.data, packet.length, destination))
                    }
                } catch (error: Exception) {
                    if (!stopped.get()) {
                        failure.set(error)
                        entered.completeExceptionally(error)
                    }
                }
            }
        } catch (error: Exception) {
            relay.close()
            try { host.shutdown() } finally { host.close() }
            throw error
        }
    }

    fun resumeHandshake() { release.countDown() }
    fun assertHealthy() { failure.get()?.let { throw AssertionError("UDP 转发失败", it) } }

    override fun close() {
        stopped.set(true)
        release.countDown()
        relay.close()
        worker.join(2000)
        try { host.shutdown() } finally { host.close() }
        check(!worker.isAlive) { "UDP 转发线程未退出" }
        assertHealthy()
    }
}
