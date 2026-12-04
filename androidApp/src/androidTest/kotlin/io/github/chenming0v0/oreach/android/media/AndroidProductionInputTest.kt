// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** 使用生产 helper 和公共 controller 的真实协程；传输回执为明确的内存夹具。 */
class AndroidProductionInputTest {
    private class Fixture {
        val target = MediaTarget(7u, 1u)
        val owner = StreamConfigurationOwner()
        val attempt = owner.begin(MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, 1u, Long.MAX_VALUE))
        var current: MediaTarget? = target
        val calls = mutableListOf<String>()
        var onNative: suspend (String) -> Unit = {}
        var onChange: suspend () -> Unit = {}
        var activeCalls = 0
        var peakCalls = 0
        val controller = CurrentStreamConfigurationController(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = when (operation) {
                "media.stream.status" -> idle
                "media.stream.change" -> { onChange(); error("夹具：提交后失败，要求停止原目标") }
                "media.input" -> input.releaseForChange(requireNotNull(owner.streamConfiguration.value.currentChange).submission.key) { native(operation) }
                "media.stop" -> input.serialized { native(operation) }
                else -> error(operation)
            }
        }, enabled = true)
        val input: AndroidProductionInput = AndroidProductionInput({ controller.inputBarrier }, { current },
            { !owner.streamConfiguration.value.currentStreamRetired },
            { owner.streamConfiguration.value.let { value ->
                value.currentChange?.takeIf { it.pending && !value.currentStreamRetired }?.submission?.key
            } })
        val barrier get() = requireNotNull(controller.inputBarrier)
        init {
            val modes = listOf(MediaRole.Host, MediaRole.Client).map { role ->
                StreamModeEvidence(StreamMode(1280, 720, 30), "fixture", role,
                    StreamModeEvidenceLevel.ConfigureAccepted, "fixture-owner", 1)
            }
            check(owner.capabilities(attempt.key, StreamConfigurationCapability(modes = modes, canConfigureNextStart = true)))
            check(owner.submitted(attempt.key, target)); check(owner.streaming(attempt.key, target))
        }
        fun attach() {
            check(owner.attachCurrent(attempt.key, target, 1u))
            check(owner.bindCurrentOptions(attempt.key, CurrentStreamOptions.parse(streamOptions(attempt.preference, false))))
        }
        suspend fun native(operation: String): String {
            activeCalls++; peakCalls = maxOf(peakCalls, activeCalls); calls += operation
            try { onNative(operation) } finally { activeCalls-- }
            return """{"schema_version":1,"accepted_count":1}"""
        }
        fun ticket() = requireNotNull(input.capture(target, false))
    }

    @Test fun oldQueuedInputIsDroppedAfterPauseAndResume(): Unit = runBlocking {
        val f = Fixture(); val old = f.ticket()
        val paused = f.barrier.pause(f.target); f.barrier.resume(paused)
        assertFalse(f.input.send(old) { f.native("old-key") })
        assertTrue(f.input.send(f.ticket()) { f.native("new-key") })
        assertEquals(listOf("new-key"), f.calls)
    }

    @Test fun pauseWaitsForInFlightNativeSend(): Unit = runBlocking {
        withTimeout(5000) {
            val f = Fixture(); val entered = CompletableDeferred<Unit>(); val leave = CompletableDeferred<Unit>()
            f.onNative = { entered.complete(Unit); leave.await() }
            val sending = async { f.input.send(f.ticket()) { f.native("key") } }
            entered.await()
            val paused = async(start = CoroutineStart.UNDISPATCHED) { f.barrier.pause(f.target) }
            assertFalse(paused.isCompleted)
            leave.complete(Unit); assertTrue(sending.await())
            val token = paused.await(); assertNull(f.input.capture(f.target, false)); f.barrier.resume(token)
        }
    }

    @Test fun pipDisableDropsQueuedInputEvenAfterReenable(): Unit = runBlocking {
        val f = Fixture(); val old = f.ticket()
        f.input.setBlocked(true)
        f.input.setEnabled(true)
        assertFalse(f.input.enabled); assertNull(f.input.capture(f.target, false))
        f.input.setEnabled(false)
        f.input.release(f.target) { f.native("release_all") }
        f.input.setBlocked(false)
        assertFalse(f.input.enabled)
        f.input.setEnabled(true)
        assertFalse(f.input.send(old) { f.native("old-key") })
        assertTrue(f.input.send(f.ticket()) { f.native("new-key") })
        assertEquals(listOf("release_all", "new-key"), f.calls)
    }

    @Test fun pipReleaseWaitsForOrdinaryInFlightInput(): Unit = runBlocking {
        withTimeout(5000) {
            val f = Fixture(); val entered = CompletableDeferred<Unit>(); val leave = CompletableDeferred<Unit>()
            f.onNative = { if (it == "key") { entered.complete(Unit); leave.await() } }
            val sending = async { f.input.send(f.ticket()) { f.native("key") } }; entered.await()
            val paused = async(start = CoroutineStart.UNDISPATCHED) { f.barrier.pause(f.target) }
            f.input.setEnabled(false)
            val releasing = async(start = CoroutineStart.UNDISPATCHED) { f.input.release(f.target) { f.native("release_all") } }
            assertFalse(releasing.isCompleted); assertNull(f.input.capture(f.target, false))
            leave.complete(Unit); sending.await(); val token = paused.await(); releasing.await()
            assertNull(f.barrier.capture(f.target))
            assertEquals(listOf("key", "release_all"), f.calls); assertEquals(1, f.peakCalls)
            f.barrier.resume(token)
        }
    }

    @Test fun controllerReleasePipReleaseAndStopShareSerialization(): Unit = runBlocking {
        withTimeout(5000) {
            val f = Fixture(); f.attach()
            val finishChange = CompletableDeferred<Unit>(); f.onChange = { finishChange.await() }
            val entered = CompletableDeferred<Unit>(); val leave = CompletableDeferred<Unit>()
            f.onNative = { if (it == "media.input") { entered.complete(Unit); leave.await() } }
            val changing = async { f.controller.changeCurrent(f.target, StreamPreference(bitrateKbps = 14000, qualityPreset = null)) }
            entered.await(); assertNull(f.barrier.capture(f.target)); f.input.setEnabled(false)
            val releasing = async(start = CoroutineStart.UNDISPATCHED) { f.input.release(f.target) { f.native("pip-release") } }
            assertFalse(releasing.isCompleted)
            leave.complete(Unit); releasing.await(); finishChange.complete(Unit)
            assertTrue(changing.await() is StreamChangeResult.Failed)
            assertEquals(listOf("media.input", "media.stop"), f.calls)
            assertEquals(1, f.peakCalls); assertTrue(f.owner.streamConfiguration.value.currentStreamRetired)
        }
    }

    @Test fun retirementAllowsOnlyInternalReleaseAndNeverRevivesOldInput(): Unit = runBlocking {
        val f = Fixture(); val old = f.ticket(); val paused = f.barrier.pause(f.target)
        f.owner.retireCurrent(f.attempt.key); f.input.setEnabled(false)
        f.input.release(f.target) { f.native("release_all") }
        f.input.setEnabled(true); f.barrier.resume(paused)
        assertNull(f.barrier.capture(f.target)); assertNull(f.input.capture(f.target, false))
        assertFalse(f.input.send(old) { f.native("old-key") })
        assertEquals(listOf("release_all"), f.calls)
    }

    @Test fun lateV2AttachKeepsSubmittedInputToken(): Unit = runBlocking {
        val f = Fixture(); val old = f.ticket()
        f.attach()
        assertEquals(old.token, f.barrier.capture(f.target))
        assertTrue(f.input.send(old) { f.native("key") })
    }

    @Test fun releaseAcknowledgementCannotCrossChangesOrSurviveFailure(): Unit = runBlocking {
        val f = Fixture(); f.attach()
        val selected = StreamPreference(bitrateKbps = 14000, qualityPreset = null)
        val first = requireNotNull(f.owner.beginChange(f.target, selected, "1".repeat(32)))
        val paused = f.barrier.pause(f.target)
        assertNotNull(runCatching { f.input.releaseForChange(first.key) { error("夹具：释放未被接受") } }.exceptionOrNull())
        f.input.release(f.target) { f.native("retry-release") }
        f.input.releaseForChange(first.key) { f.native("confirmed-release") }
        f.input.release(f.target) { f.native("duplicate-release") }
        f.owner.failCurrentChange(first.key, "夹具：准备拒绝", false)
        f.input.release(f.target) { f.native("after-finished") }
        check(f.owner.beginChange(f.target, selected, "2".repeat(32)) != null)
        f.input.release(f.target) { f.native("second-change-release") }
        assertEquals(listOf("retry-release", "confirmed-release", "after-finished", "second-change-release"), f.calls)
        f.barrier.resume(paused)
    }

    @Test fun oldTargetReleaseCannotReachReplacementSession(): Unit = runBlocking {
        val f = Fixture(); val old = f.ticket()
        f.current = MediaTarget(8u, 2u)
        f.input.release(f.target) { f.native("old-release") }
        assertFalse(f.input.send(old) { f.native("old-key") }); assertTrue(f.calls.isEmpty())
    }

    private companion object {
        const val idle = """{"schema_version":2,"session_id":"session","target":{"schema_version":1,"media_id":7,"generation":1},"request_id":null,"outcome":"idle","phase":"stable","stream_revision":1,"applied_revision":null,"from_stream_revision":null,"to_stream_revision":null,"requested":null,"capability":{"control_version":2,"route_epoch_version":2,"can_change_current":true,"reason":null},"current_stream_usable":true,"cleanup_pending":false,"remaining_ms":null,"observed":{"host":null,"decoder":null,"first_presented":null,"measured":null},"missing_evidence":[],"error":null}"""
    }
}
