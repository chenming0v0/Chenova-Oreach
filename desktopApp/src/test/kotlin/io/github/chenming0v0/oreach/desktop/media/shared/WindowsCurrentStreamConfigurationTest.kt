// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.desktop.*
import io.github.chenming0v0.oreach.desktop.media.app.jsonObject
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsCurrentStreamConfigurationTest {
    private suspend fun configured(f: SharedMediaFixture): Pair<StreamConfigurationOwner, WindowsStreamConfiguration> {
        val owner = StreamConfigurationOwner()
        val stream = WindowsStreamConfiguration(owner, owner.begin(f.auth))
        stream.options(f.backend.offer(), f.auth, jsonObject(f.backend.request("media.capabilities", "{}")), true)
        stream.submitted(f.target); stream.streaming(f.target)
        return owner to stream
    }
    private fun idle(f: SharedMediaFixture, session: String = f.auth.sessionId) = CurrentStreamStatus(
        session, f.target, null, CurrentStreamOutcome.Idle, CurrentStreamPhase.Stable, 1uL, null, null, null, null,
        CurrentStreamCapability(2u, 2u, true, null), true, false, null,
        CurrentStreamObservation(null, null, null, null), emptyList(), null)

    @Test fun controllerDelegatesTheSameOwnerAndDefaultUnsupportedHasNoRequests() = runTest {
        val owner = StreamConfigurationOwner(); var calls = 0
        val adapter = WindowsCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String { calls++; error("unexpected") }
        })
        assertSame(owner.streamConfiguration, adapter.port.streamConfiguration)
        assertIs<StreamChangeResult.Unsupported>(adapter.port.changeCurrent(MediaTarget(42u,1u), StreamPreference()))
        assertEquals(0, calls); assertNull(adapter.port.inputBarrier)
    }
    @Test fun actualInitialOptionsRemainBoundWhenNextPreferenceChanges() = runTest {
        val f = SharedMediaFixture(this); val (owner, stream) = configured(f)
        owner.saveNextStart(owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = 14000, qualityPreset = "超清"))
        assertTrue(stream.attachCurrent(f.target, idle(f)))
        val current = requireNotNull(owner.streamConfiguration.value.currentStream)
        assertEquals(8000u, current.options?.bitrateKbps); assertEquals("stereo", current.options?.audio)
        assertEquals(14000, owner.streamConfiguration.value.nextPreference.bitrateKbps)
    }
    @Test fun foreignSessionAndUnconfirmedRevisionCannotAttach() = runTest {
        val f = SharedMediaFixture(this); val (owner, stream) = configured(f)
        assertFalse(stream.attachCurrent(f.target, idle(f, "other")))
        assertFalse(stream.attachCurrent(f.target, idle(f).copy(streamRevision = 2u)))
        assertNull(owner.streamConfiguration.value.currentStream)
    }
    @Test fun retirementBeforeLateStatusCannotReviveTheOwner() = runTest {
        val f = SharedMediaFixture(this); val (owner, stream) = configured(f)
        stream.retireCurrent()
        assertFalse(stream.attachCurrent(f.target, idle(f)))
        assertTrue(owner.streamConfiguration.value.currentStreamRetired)
    }
    @Test fun legacyStatusFailureStaysOutOfTheMediaStopPath() = runTest {
        val f = SharedMediaFixture(this); val (owner, stream) = configured(f)
        val adapter = WindowsCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String {
                assertEquals("media.stream.status", operation); error("旧运行时不支持v2")
            }
        }, enabled = true)
        assertFalse(adapter.attach(stream, f.target))
        assertNotNull(requireNotNull(adapter.port.inputBarrier).capture(f.target))
        assertFalse(owner.streamConfiguration.value.currentStreamRetired)
        assertFalse(f.calls.contains("media.stop"))
    }
    @Test fun platformKeepsSurfaceVolumeAndFullscreenAcrossUnsupported() = runTest {
        val f = SharedMediaFixture(this); f.start(); f.port.present(f.playing()); runCurrent()
        f.port.setVolume(f.target, 57); f.port.setFullscreen(f.target, true)
        val before = f.calls.toList()
        val input = requireNotNull(f.port.streamConfigurationPort.inputBarrier)
        assertNotNull(input.capture(f.target))
        assertIs<StreamChangeResult.Unsupported>(f.port.streamConfigurationPort.changeCurrent(f.target, StreamPreference(bitrateKbps = 14000)))
        val stale = assertIs<StreamChangeResult.Unsupported>(f.port.streamConfigurationPort.changeCurrent(f.target.copy(mediaId = 9u), StreamPreference()))
        assertTrue(stale.reason.contains("失效"))
        assertEquals(before, f.calls); assertEquals(57, f.port.state.value.volume); assertTrue(f.port.state.value.fullscreen)
        assertFalse(f.surface.disposed); f.port.release(f.auth)
        assertTrue(f.port.streamConfigurationPort.streamConfiguration.value.currentStreamRetired)
        assertNull(input.capture(f.target))
    }
}

/** 云端同机双 JVM 入口：真实手动授权、共享 controller 和生产 Surface 输入链。 */
object WindowsCurrentStreamCloud {
    private fun env(name: String) = requireNotNull(System.getenv(name)) { "缺少云端参数$name" }
    private fun number(value: JsonObject, key: String) = value.getValue(key).jsonPrimitive.content.toULong()
    private fun save(path: Path, value: JsonElement) = Files.writeString(path, "$value\n")

    private class Cycle(val staleKey: Int, val pausedKey: Int) {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var released: JsonObject? = null
        var response: JsonObject? = null
        var pausedEvents = emptyList<Long>()
    }

    /** 只控制发送时序及观察；事件仍由真实 Mapper/Queue 编码、隔离并发往原 Engine。 */
    private class InputEvidence(private val backend: NativeSharedMediaBackend, private val output: Path) {
        lateinit var barrier: MediaInputBarrier
        lateinit var target: MediaTarget
        lateinit var canvas: java.awt.Canvas
        @Volatile var cycle: Cycle? = null
        private val monitor = Any()
        private var sequence = 0L
        private var windowIdentity: List<JsonElement>? = null

        fun record(kind: String, body: JsonObject): Long = synchronized(monitor) {
            val index = ++sequence
            val row = buildJsonObject {
                put("sequence", index); put("kind", kind); put("monotonic_ns", System.nanoTime()); put("body", body)
            }
            Files.writeString(output.resolve("input-events.jsonl"), "$row\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            index
        }

        suspend fun window(stage: String, predicate: (JsonObject) -> Boolean): JsonObject = withTimeout(15_000) {
            while (true) {
                val current = try {
                    jsonObject(Files.readString(Path.of(env("OREACH_STREAM_OS_EVIDENCE"))))
                } catch (_: java.io.IOException) {
                    delay(30); continue
                } catch (_: kotlinx.serialization.SerializationException) {
                    delay(30); continue
                }
                val identity = listOf("pid", "hwnd", "nonce").map { current.getValue(it) }
                if (windowIdentity == null) windowIdentity = identity else check(windowIdentity == identity)
                check(current["trace_truncated"] == JsonPrimitive(false)) { "OS 消息记录截断" }
                if (predicate(current)) {
                    save(output.resolve("os-$stage.json"), current)
                    record("os_observation", buildJsonObject { put("stage", stage); put("observation", current) })
                    return@withTimeout current
                }
                delay(30)
            }
            @Suppress("UNREACHABLE_CODE") error("OS 观察未完成")
        }

        suspend fun focusWindow() {
            val observed = window("ready") { number(it, "hwnd") > 0uL }
            val hwnd = com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Pointer(number(observed, "hwnd").toLong()))
            val user = com.sun.jna.platform.win32.User32.INSTANCE
            check(user.SetWindowPos(hwnd, com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Pointer(-1L)),
                0, 0, 0, 0, 0x0001 or 0x0002 or 0x0010))
            check(user.SetForegroundWindow(hwnd)) { "无法激活真实 host 输入反馈窗口" }
            window("focused") { it["focused"] == JsonPrimitive(true) }
        }

        suspend fun key(code: Int, down: Boolean): Long = withContext(Dispatchers.Swing) {
            val token = barrier.capture(target)
            val event = java.awt.event.KeyEvent(canvas,
                if (down) java.awt.event.KeyEvent.KEY_PRESSED else java.awt.event.KeyEvent.KEY_RELEASED,
                System.currentTimeMillis(), 0, code, java.awt.event.KeyEvent.CHAR_UNDEFINED)
            val listener = canvas.keyListeners.single()
            check(listener.javaClass.name.contains("DesktopInputMapper"))
            val index = record("mapper_event", buildJsonObject {
                put("key_code", code); put("down", down); put("epoch", token?.inputEpoch?.let(::JsonPrimitive) ?: JsonNull)
                put("listener", listener.javaClass.name)
            })
            if (down) listener.keyPressed(event) else listener.keyReleased(event)
            index
        }

        suspend fun queueSend(body: String) {
            val payload = jsonObject(body)
            val response = jsonObject(backend.request("media.input", body))
            check(response["accepted_count"] == JsonPrimitive(payload.getValue("events").jsonArray.size))
            record("queue_send", buildJsonObject {
                put("payload", payload); put("response", response)
                put("epoch", barrier.capture(target)?.inputEpoch?.let(::JsonPrimitive) ?: JsonNull)
            })
            val pending = cycle
            if (pending != null && payload.getValue("events").jsonArray.any {
                it.jsonObject["virtual_key"] == JsonPrimitive(0xa0) && it.jsonObject["action"] == JsonPrimitive("down")
            }) {
                pending.entered.complete(Unit)
                pending.finish.await()
            }
        }

        suspend fun request(operation: String, payload: String): String {
            record("controller_request", buildJsonObject { put("operation", operation); put("payload", jsonObject(payload)) })
            val raw = backend.request(operation, payload)
            record("controller_reply", buildJsonObject { put("operation", operation); put("response", jsonObject(raw)) })
            if (operation == CurrentStreamRequests.changeOperation || operation == CurrentStreamRequests.statusOperation) {
                Files.writeString(output.resolve("client-status.jsonl"), "$raw\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            }
            if (operation == "media.input") {
                val pending = requireNotNull(cycle)
                check(barrier.capture(target) == null)
                pending.response = jsonObject(raw)
                pending.released = window("released-${pending.staleKey}") {
                    it["shift_pressed"] == JsonPrimitive(false) && it["buttons_down"] == JsonPrimitive(0)
                }
                pending.pausedEvents = listOf(key(pending.pausedKey, true), key(pending.pausedKey, false))
            }
            return raw
        }
    }

    @JvmStatic fun main(args: Array<String>) { runBlocking {
        check(env("GITHUB_ACTIONS") == "true" && env("RUNNER_ENVIRONMENT") == "github-hosted")
        check(!env("COMPUTERNAME").equals("hei1491", true) && !java.awt.GraphicsEnvironment.isHeadless())
        val role = env("OREACH_STREAM_ROLE"); check(role in setOf("host", "client"))
        val host = role == "host"; val other = if (host) "client" else "host"
        val exchange = Path.of(env("OREACH_STREAM_EXCHANGE")).toRealPath()
        val output = Path.of(env("OREACH_STREAM_OUTPUT")).toRealPath()
        val root = Path.of(env("OREACH_MEDIA_INSTALL_ROOT")).toRealPath()
        val paths = DesktopPaths.resolve(Path.of(env("OREACH_MEDIA_PRIVATE_DATA")))
        System.setProperty("oreach.install.root", root.toString())
        System.setProperty("oreach.native.dir", root.resolve("resources/native").toString())
        fun publish(name: String, value: String) {
            val temp = Files.createTempFile(exchange, ".stream-", ".tmp")
            Files.writeString(temp, value); Files.move(temp, exchange.resolve(name), StandardCopyOption.ATOMIC_MOVE)
        }
        suspend fun receive(name: String): String = withTimeout(180_000) {
            while (!Files.isRegularFile(exchange.resolve(name))) delay(100)
            Files.readString(exchange.resolve(name))
        }
        val engine = DesktopEnginePort.open(DpapiSecretStore(paths.secrets), paths)
        val backend = NativeSharedMediaBackend(engine)
        val owner = StreamConfigurationOwner()
        val input = InputEvidence(backend, output)
        val current = WindowsCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String) = input.request(operation, payload)
        }, enabled = true)
        var stream: WindowsStreamConfiguration? = null
        var authorization: ULong? = null
        var sessionId: String? = null
        var target: MediaTarget? = null
        var surface: SharedMediaSurface? = null
        var surfaceId: ULong? = null
        var nativeClosed = false
        var surfaceReleased = false
        var shutdown = false
        var failure: Throwable? = null
        val rows = mutableListOf<JsonObject>()
        val inputRows = mutableListOf<JsonObject>()
        val cleanupErrors = mutableListOf<String>()
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val work = requireNotNull(coroutineContext[Job])
        val cancellation = launch {
            while (isActive) {
                if (Files.exists(exchange.resolve("abort"))) { work.cancel(CancellationException("双端编排请求关闭")); break }
                delay(100)
            }
        }
        suspend fun snapshot(): JsonObject = jsonObject(backend.request("media.snapshot", requireNotNull(target).payload()))
        fun saveHostLogs() {
            if (!host || !Files.isDirectory(paths.data)) return
            Files.walk(paths.data).use { files ->
                files.filter { Files.isRegularFile(it) && it.fileName.toString() in setOf("sunshine-private.log", "oreach-stream-events.jsonl", "oreach-stream-stdout.log") }
                    .forEach { Files.copy(it, output.resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
            }
        }
        suspend fun stopNative() {
            stream?.retireCurrent()
            saveHostLogs()
            target?.let {
                backend.request("media.stop", it.payload())
                withTimeout(20_000) { while (snapshot()["phase"] != JsonPrimitive("closed")) delay(50) }
                save(output.resolve("closed-snapshot.json"), snapshot())
            }
            authorization?.let { id ->
                backend.cancel(id)
                withTimeout(20_000) {
                    while (true) {
                        try {
                            backend.release(id); break
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            delay(100)
                        }
                    }
                }
            }
            nativeClosed = true
        }
        suspend fun closeSession() {
            stream?.retireCurrent()
            withContext(Dispatchers.Swing) { if (surface != null) surface?.close() else stopNative() }
            surfaceReleased = true
            stream?.closed()
        }
        var children = emptyList<Long>()
        try {
            check(engine.mediaConfigurationError == null) { engine.mediaConfigurationError.orEmpty() }
            val identity = jsonObject(backend.request("info", "{}")).getValue("public_key").jsonPrimitive.content
            publish("$role.identity", identity)
            val peer = receive("$other.identity"); check(peer != identity) { "两端复用了同一个 Engine 身份" }
            val invitation = if (host) null else receive("stream.invitation")
            val id = backend.begin(if (host) PlatformMediaRole.HOST else PlatformMediaRole.CLIENT, peer, true, invitation,
                if (host) env("OREACH_MEDIA_ADVERTISE_IP") else null)
            authorization = id
            if (host) withTimeout(30_000) {
                while (true) { val view = backend.authorization(id); if (view.invitation != null) { publish("stream.invitation", view.invitation!!); break }; delay(50) }
            }
            val approved = withTimeout(90_000) {
                var view = backend.authorization(id)
                while (view.phase != MediaAuthorizationPhase.READY) {
                    check(view.phase !in setOf(MediaAuthorizationPhase.FAILED, MediaAuthorizationPhase.CANCELLED)) { view.failure.orEmpty() }
                    delay(50); view = backend.authorization(id)
                }
                view
            }
            sessionId = requireNotNull(approved.sessionId)
            val local = jsonObject(backend.request("media.capabilities", "{\"schema_version\":1}"))
            val options = if (host) {
                val display = local.getValue("host").jsonObject.getValue("displays").jsonArray.first().jsonObject.getValue("display_id").jsonPrimitive.content
                hostOptions(local, display).also { check(jsonObject(it)["audio"] == JsonPrimitive("stereo")) }
            } else {
                receive("host.prepared")
                val offer = backend.offer()
                // 手动授权视图没有业务 profile/route/expiry；owner 仅消费真实 session/generation。
                val auth = MediaAuthorization("", "", requireNotNull(sessionId), requireNotNull(approved.peerDeviceId), peer,
                    MediaRole.Client, approved.generation, 0)
                check(inputSupported(offer, auth) && stereoSupported(offer, auth))
                check(local.getValue("client").jsonObject.getValue("audio").jsonObject["playback"] == JsonPrimitive(true))
                val configured = WindowsStreamConfiguration(owner, owner.begin(auth)); stream = configured
                val selected = configured.options(offer, auth, local, true)
                save(output.resolve("initial-options.json"), jsonObject(selected))
                save(output.resolve("capabilities.json"), local); save(output.resolve("offer.json"), jsonObject(offer))
                surface = withContext(Dispatchers.Swing) {
                    WindowsSharedSurfaceFactory(engine.nativeLibrary).create(backend.token(), input::queueSend, { stopNative() },
                        { failed.set(IllegalStateException("验证期间窗口被关闭")) }, { failed.set(it) })
                }
                surfaceId = withContext(Dispatchers.Swing) { requireNotNull(surface).ready() }
                selected
            }
            val accepted = jsonObject(backend.start(id, options, surfaceId))
            val active = MediaTarget(number(accepted, "media_id"), number(accepted, "generation")); target = active
            stream?.submitted(active)
            if (host) {
                withTimeout(90_000) {
                    while (true) {
                        val prepared = snapshot(); check(prepared["error"] == JsonNull) { prepared.toString() }
                        if (prepared.getValue("operation").jsonObject["state"] == JsonPrimitive("succeeded")) break
                        delay(50)
                    }
                }
                publish("host.prepared", "ready")
            }
            withTimeout(90_000) {
                while (true) {
                    failed.get()?.let { throw it }; val s = snapshot(); check(s["error"] == JsonNull) { s.toString() }
                    if (s["phase"] == JsonPrimitive(if (host) "host_active" else "streaming") &&
                        (host || number(s.getValue("statistics").jsonObject, "frames_presented") > 0uL)) break
                    delay(50)
                }
            }
            save(output.resolve("initial-snapshot.json"), snapshot())
            children = ProcessHandle.current().descendants().use { it.filter { p -> p.info().command().orElse("").endsWith("sunshine.exe", true) }.map { p -> p.pid() }.toList() }
            if (host) {
                receive("client.applied"); saveHostLogs(); publish("host.captured", "ready")
                receive("client.stopped")
            } else {
                val configured = requireNotNull(stream); configured.streaming(active)
                input.target = active; input.barrier = requireNotNull(current.port.inputBarrier)
                check(current.attach(configured, active)) { "真实初次 status/options 未绑定共享 owner" }
                val attached = requireNotNull(owner.streamConfiguration.value.currentStream)
                val before = backend.request(CurrentStreamRequests.statusOperation, configured.currentStatusRequest(active))
                val initial = CurrentStreamStatus.parse(before)
                check(initial.streamRevision == 1uL && initial.capability.canChangeCurrent)
                check(attached.options == CurrentStreamOptions.parse(options))
                withContext(Dispatchers.Swing) {
                    requireNotNull(surface).bind(active, input.barrier) { !owner.streamConfiguration.value.currentStreamRetired }
                    surface?.geometry(1280, 720); surface?.fullscreen(true); surface?.input(true)
                }
                val frame = withContext(Dispatchers.Swing) { java.awt.Window.getWindows().filterIsInstance<javax.swing.JFrame>().single { it.title == "辰夕易达 · 远程画面" } }
                input.canvas = withContext(Dispatchers.Swing) { frame.contentPane.components.filterIsInstance<java.awt.Canvas>().single() }
                fun hwnd() = com.sun.jna.Pointer.nativeValue(com.sun.jna.Native.getComponentPointer(input.canvas)).toULong()
                val originalHwnd = withContext(Dispatchers.Swing) { hwnd() }
                backend.setVolume(id, active, 57)
                input.focusWindow()
                Files.writeString(output.resolve("initial-status.json"), before)
                save(output.resolve("initial-snapshot.json"), snapshot())
                save(output.resolve("surface-initial.json"), buildJsonObject {
                    put("authorization_id", JsonPrimitive(id)); put("surface_id", JsonPrimitive(requireNotNull(surfaceId))); put("hwnd", JsonPrimitive(originalHwnd))
                })
                for ((index, budget) in listOf(14000, 8000).withIndex()) {
                    val cycle = Cycle(90 - index, 81 + index); input.cycle = cycle
                    val oldToken = requireNotNull(input.barrier.capture(active))
                    input.key(java.awt.event.KeyEvent.VK_SHIFT, true)
                    withTimeout(10_000) { cycle.entered.await() }
                    val pressed = input.window("pressed-$index") { it["shift_pressed"] == JsonPrimitive(true) && it["focused"] == JsonPrimitive(true) }
                    val pending = async { current.port.changeCurrent(active, owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = budget)) }
                    val staleEvents: List<Long>
                    try {
                        withTimeout(10_000) { while (owner.streamConfiguration.value.currentChange?.pending != true) delay(10) }
                        yield()
                        check(input.barrier.capture(active) == oldToken && !pending.isCompleted)
                        staleEvents = listOf(input.key(cycle.staleKey, true), input.key(cycle.staleKey, false))
                    } finally { cycle.finish.complete(Unit) }
                    check(pending.await() is StreamChangeResult.Current)
                    val change = requireNotNull(owner.streamConfiguration.value.currentChange)
                    val status = requireNotNull(change.status); check(status.strictApplied()) { status.toString() }
                    val resumed = requireNotNull(input.barrier.capture(active)); check(resumed.inputEpoch > oldToken.inputEpoch)
                    val raw = backend.request(CurrentStreamRequests.statusOperation, CurrentStreamRequests.status(change.key.attempt, active, change.key.requestId))
                    check(CurrentStreamStatus.parse(raw, change.submission) == status)
                    input.cycle = null
                    input.key(65 + index, true); input.key(65 + index, false)
                    val observed = input.window("resumed-$index") {
                        it["focused"] == JsonPrimitive(true) && it["shift_pressed"] == JsonPrimitive(false) &&
                            number(it, "key_down") > number(requireNotNull(cycle.released), "key_down") &&
                            number(it, "key_up") > number(requireNotNull(cycle.released), "key_up")
                    }
                    check(backend.authorization(id).sessionId == sessionId)
                    check(withContext(Dispatchers.Swing) { hwnd() } == originalHwnd)
                    val windowStyle = withContext(Dispatchers.Swing) {
                        com.sun.jna.platform.win32.User32.INSTANCE.GetWindowLong(
                            com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getWindowPointer(frame)), -16)
                    }
                    check((windowStyle and 0x00cf0000) == 0)
                    val first = snapshot().getValue("statistics").jsonObject
                    val progress = withTimeout(15_000) {
                        var s = snapshot()
                        while (number(s.getValue("statistics").jsonObject, "frames_presented") <= number(first, "frames_presented") + 10uL ||
                            number(s.getValue("statistics").jsonObject, "audio_frames_played") <= number(first, "audio_frames_played")) {
                            failed.get()?.let { throw it }; delay(100); s = snapshot()
                        }
                        s
                    }
                    rows += buildJsonObject {
                        put("authorization_id", JsonPrimitive(id)); put("surface_id", JsonPrimitive(requireNotNull(surfaceId))); put("hwnd", JsonPrimitive(originalHwnd))
                        put("volume", 57); put("window_style", windowStyle); put("release_all", requireNotNull(cycle.response))
                        put("status", jsonObject(raw)); put("snapshot", progress)
                    }
                    inputRows += buildJsonObject {
                        put("request_id", change.key.requestId); put("from_epoch", oldToken.inputEpoch); put("to_epoch", resumed.inputEpoch)
                        put("stale_key", cycle.staleKey); put("paused_key", cycle.pausedKey); put("fresh_key", 65 + index)
                        put("stale_events", JsonArray(staleEvents.map(::JsonPrimitive))); put("paused_events", JsonArray(cycle.pausedEvents.map(::JsonPrimitive)))
                        put("pressed", pressed); put("released", requireNotNull(cycle.released)); put("resumed", observed)
                    }
                    save(output.resolve("input-result.json"), buildJsonObject { put("rows", JsonArray(inputRows)) })
                }
                publish("client.applied", "ready"); receive("host.captured")
                input.key(java.awt.event.KeyEvent.VK_SHIFT, true)
                val finalPressed = input.window("final-pressed") { it["shift_pressed"] == JsonPrimitive(true) }
                closeSession()
                val finalReleased = input.window("final-released") {
                    it["shift_pressed"] == JsonPrimitive(false) && it["buttons_down"] == JsonPrimitive(0) && number(it, "key_up") > number(finalPressed, "key_up")
                }
                check(input.barrier.capture(active) == null)
                failed.get()?.let { throw it }
                save(output.resolve("input-result.json"), buildJsonObject {
                    put("kind", "shared-controller-production-mapper-os"); put("rows", JsonArray(inputRows))
                    put("final_pressed", finalPressed); put("final_released", finalReleased); put("retired", owner.streamConfiguration.value.currentStreamRetired)
                })
                publish("client.stopped", "closed")
            }
            if (!nativeClosed) closeSession()
            check(children.none { ProcessHandle.of(it).map { p -> p.isAlive }.orElse(false) })
        } catch (error: Throwable) {
            failure = error
            runCatching { Files.writeString(exchange.resolve("abort"), "stop\n") }
            throw error
        } finally {
            cancellation.cancel()
            input.cycle?.finish?.complete(Unit)
            withContext(NonCancellable) {
                runCatching { saveHostLogs() }.onFailure { cleanupErrors += it.toString() }
                if (!nativeClosed || !surfaceReleased) runCatching { withTimeout(30_000) { closeSession() } }.onFailure { cleanupErrors += it.toString() }
                runCatching { withContext(Dispatchers.IO) { engine.shutdown() }; shutdown = true }.onFailure { cleanupErrors += it.toString() }
                save(output.resolve("$role-result.json"), buildJsonObject {
                    put("kind", "windows_same_approval_engine"); put("role", role); put("session_id", sessionId?.let(::JsonPrimitive) ?: JsonNull)
                    put("authorization_id", authorization?.let(::JsonPrimitive) ?: JsonNull); put("target", target?.let { jsonObject(it.payload()) } ?: JsonNull)
                    put("source_sha", env("GITHUB_SHA")); put("pid", ProcessHandle.current().pid()); put("rows", JsonArray(rows))
                    put("closed", nativeClosed && shutdown && cleanupErrors.isEmpty()); put("surface_released", surfaceReleased)
                    put("sunshine_pids", JsonArray(children.map(::JsonPrimitive))); put("cleanup_errors", JsonArray(cleanupErrors.map(::JsonPrimitive)))
                    put("error", failure?.toString()?.let(::JsonPrimitive) ?: JsonNull)
                })
                check(cleanupErrors.isEmpty()) { cleanupErrors.joinToString() }
            }
        }
    } }
}
