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
import java.util.UUID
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
        owner.saveNextStart(owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = 14000))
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

/** 新双机云端入口由run_stream_change.py显式执行，不计入普通JUnit或旧双轮场景。 */
object WindowsCurrentStreamCloud {
    private fun env(name: String) = requireNotNull(System.getenv(name)) { "缺少云端参数$name" }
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
        var authorization: ULong? = null
        var target: MediaTarget? = null
        var surface: SharedMediaSurface? = null
        var surfaceId: ULong? = null
        val rows = mutableListOf<JsonObject>()
        var closed = false
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        suspend fun snapshot(): JsonObject = jsonObject(backend.request("media.snapshot", requireNotNull(target).payload()))
        suspend fun stopNative() {
            target?.let {
                backend.request("media.stop", it.payload())
                withTimeout(20_000) { while (snapshot()["phase"] != JsonPrimitive("closed")) delay(50) }
            }
            authorization?.let { id -> backend.cancel(id); backend.release(id) }
        }
        fun saveHostLogs() {
            Files.walk(paths.data).use { files ->
                files.filter { Files.isRegularFile(it) && it.fileName.toString() in setOf("sunshine-private.log", "oreach-stream-events.jsonl", "oreach-stream-stdout.log") }
                    .forEach { Files.copy(it, output.resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
            }
        }
        try {
            check(engine.mediaConfigurationError == null) { engine.mediaConfigurationError.orEmpty() }
            val identity = jsonObject(backend.request("info", "{}")).getValue("public_key").jsonPrimitive.content
            publish("$role.identity", identity)
            val peer = receive("$other.identity")
            val invitation = if (host) null else receive("stream.invitation")
            val id = backend.begin(if (host) PlatformMediaRole.HOST else PlatformMediaRole.CLIENT, peer, true, invitation,
                if (host) env("OREACH_MEDIA_ADVERTISE_IP") else null)
            authorization = id
            if (host) {
                withTimeout(30_000) {
                    while (true) { val view = backend.authorization(id); if (view.invitation != null) { publish("stream.invitation", view.invitation!!); break }; delay(50) }
                }
            }
            val approved = withTimeout(90_000) {
                var view = backend.authorization(id)
                while (view.phase != MediaAuthorizationPhase.READY) {
                    check(view.phase !in setOf(MediaAuthorizationPhase.FAILED, MediaAuthorizationPhase.CANCELLED)) { view.failure.orEmpty() }
                    delay(50); view = backend.authorization(id)
                }
                view
            }
            val sessionId = requireNotNull(approved.sessionId)
            val local = jsonObject(backend.request("media.capabilities", "{\"schema_version\":1}"))
            val options = if (host) {
                val display = local.getValue("host").jsonObject.getValue("displays").jsonArray.first().jsonObject.getValue("display_id").jsonPrimitive.content
                hostOptions(local, display)
            } else {
                val offer = jsonObject(backend.offer()); check(offer.getValue("session_id").jsonPrimitive.content == sessionId)
                check(local.getValue("client").jsonObject.getValue("audio").jsonObject.getValue("playback") == JsonPrimitive(true))
                check(offer.getValue("audio").jsonObject.getValue("modes").jsonArray.contains(JsonPrimitive("stereo")))
                surface = withContext(Dispatchers.Swing) {
                    WindowsSharedSurfaceFactory(engine.nativeLibrary).create(backend.token(),
                        { body -> backend.request("media.input", body); Unit }, { stopNative() },
                        { failed.set(IllegalStateException("验证期间窗口被关闭")) }, { failed.set(it) })
                }
                surfaceId = withContext(Dispatchers.Swing) { requireNotNull(surface).ready() }
                clientOptions(StreamPreference(), true)
            }
            val accepted = jsonObject(backend.start(id, options, surfaceId))
            target = MediaTarget(accepted.getValue("media_id").jsonPrimitive.content.toULong(), accepted.getValue("generation").jsonPrimitive.content.toULong())
            withTimeout(90_000) {
                while (true) {
                    failed.get()?.let { throw it }; val s = snapshot(); check(s["error"] == JsonNull) { s.toString() }
                    if (s["phase"] == JsonPrimitive(if (host) "host_active" else "streaming")) break
                    delay(50)
                }
            }
            if (host) {
                receive("client.applied"); saveHostLogs(); publish("host.captured", "ready")
            } else {
                val active = requireNotNull(target)
                withContext(Dispatchers.Swing) { requireNotNull(surface).bind(active) { false }; surface?.fullscreen(true) }
                val frame = withContext(Dispatchers.Swing) { java.awt.Window.getWindows().filterIsInstance<javax.swing.JFrame>().single { it.title == "辰夕易达 · 远程画面" } }
                val canvas = withContext(Dispatchers.Swing) { frame.contentPane.components.filterIsInstance<java.awt.Canvas>().single() }
                val hwnd = withContext(Dispatchers.Swing) { com.sun.jna.Pointer.nativeValue(com.sun.jna.Native.getComponentPointer(canvas)).toULong() }
                backend.setVolume(id, active, 57)
                val attempt = StreamAttemptKey(sessionId, active.generation, 1, active)
                val before = backend.request(CurrentStreamRequests.statusOperation, CurrentStreamRequests.status(attempt, active))
                val initial = CurrentStreamStatus.parse(before)
                check(initial.streamRevision == 1uL && initial.capability.canChangeCurrent)
                Files.writeString(output.resolve("initial-status.json"), before)
                Files.writeString(output.resolve("initial-snapshot.json"), snapshot().toString())
                var previousSink: ULong? = initial.observed.decoder?.sinkInstance
                var previousSerial: ULong? = initial.observed.host?.sessionSerial
                var from = 1uL
                for (budget in listOf(14000u, 8000u)) {
                    val release = buildJsonObject {
                        put("schema_version", 1); put("media_id", JsonPrimitive(active.mediaId)); put("generation", JsonPrimitive(active.generation))
                        put("events", JsonArray(listOf(buildJsonObject { put("kind", "release_all") })))
                    }.toString()
                    val released = jsonObject(backend.request("media.input", release)); check(released.getValue("accepted_count") == JsonPrimitive(1))
                    val submission = CurrentStreamSubmission(CurrentStreamKey(attempt, active, UUID.randomUUID().toString().replace("-", ""), from, null),
                        CurrentStreamOptions(1280,720,30,budget,"h264",8,false,"stereo",1024))
                    val history = output.resolve("client-status.jsonl")
                    var raw = backend.request(CurrentStreamRequests.changeOperation, CurrentStreamRequests.change(submission))
                    var status = CurrentStreamStatus.parse(raw, submission)
                    withTimeout(65_000) {
                        while (true) {
                            Files.writeString(history, raw + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                            failed.get()?.let { throw it }
                            if (status.outcome != CurrentStreamOutcome.Pending) break
                            delay(50)
                            raw = backend.request(CurrentStreamRequests.statusOperation, CurrentStreamRequests.status(attempt, active, submission.key.requestId))
                            status = CurrentStreamStatus.parse(raw, submission)
                        }
                    }
                    check(status.strictApplied()) { raw }
                    val decoder = requireNotNull(status.observed.decoder); val hostReceipt = requireNotNull(status.observed.host)
                    check(decoder.sinkInstance != previousSink && (previousSerial == null || hostReceipt.sessionSerial > previousSerial!!))
                    check(backend.authorization(id).sessionId == sessionId)
                    check(withContext(Dispatchers.Swing) { com.sun.jna.Pointer.nativeValue(com.sun.jna.Native.getComponentPointer(canvas)).toULong() } == hwnd)
                    val windowStyle = withContext(Dispatchers.Swing) {
                        com.sun.jna.platform.win32.User32.INSTANCE.GetWindowLong(
                            com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getWindowPointer(frame)), -16)
                    }
                    check((windowStyle and 0x00cf0000) == 0)
                    val first = snapshot().getValue("statistics").jsonObject
                    val progress = withTimeout(15_000) {
                        var s = snapshot()
                        while (s.getValue("statistics").jsonObject.getValue("frames_presented").jsonPrimitive.content.toULong() <= first.getValue("frames_presented").jsonPrimitive.content.toULong() + 10u ||
                            s.getValue("statistics").jsonObject.getValue("audio_frames_played").jsonPrimitive.content.toULong() <= first.getValue("audio_frames_played").jsonPrimitive.content.toULong()) {
                            delay(100); s = snapshot()
                        }
                        s
                    }
                    rows += buildJsonObject {
                        put("authorization_id", JsonPrimitive(id)); put("surface_id", JsonPrimitive(requireNotNull(surfaceId))); put("hwnd", JsonPrimitive(hwnd))
                        put("volume", 57); put("window_style", windowStyle); put("release_all", released); put("status", jsonObject(raw)); put("snapshot", progress)
                    }
                    from = status.streamRevision; previousSink = decoder.sinkInstance; previousSerial = hostReceipt.sessionSerial
                }
                publish("client.applied", "ready"); receive("host.captured")
            }
            val children = ProcessHandle.current().descendants().use { it.filter { p -> p.info().command().orElse("").endsWith("sunshine.exe", true) }.map { p -> p.pid() }.toList() }
            withContext(Dispatchers.Swing) { if (surface != null) surface?.close() else stopNative() }
            closed = true
            check(children.none { ProcessHandle.of(it).map { p -> p.isAlive }.orElse(false) })
            Files.writeString(output.resolve("$role-result.json"), buildJsonObject {
                put("kind", "windows_same_approval_engine"); put("role", role); put("session_id", sessionId)
                put("authorization_id", JsonPrimitive(id)); put("target", jsonObject(requireNotNull(target).payload()))
                put("source_sha", env("GITHUB_SHA")); put("rows", JsonArray(rows)); put("closed", closed)
                put("surface_released", surface == null || closed); put("sunshine_pids", JsonArray(children.map { JsonPrimitive(it) }))
            }.toString())
        } finally {
            if (host) runCatching { saveHostLogs() }
            if (!closed) runCatching { withContext(Dispatchers.Swing) { if (surface != null) surface?.close() else stopNative() } }
            engine.shutdown()
        }
    }
    }
}
