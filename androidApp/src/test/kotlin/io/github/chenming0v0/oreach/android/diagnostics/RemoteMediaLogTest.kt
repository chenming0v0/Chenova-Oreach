// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RemoteMediaLogTest {
    private fun snapshot(phase: String = "streaming", error: String = "null", frames: Int = 30) = """
        {"context":{"media_id":12,"generation":2,"peer_device_id":"private-peer"},"phase":"$phase","error":$error,
         "statistics":{"frames_received":$frames,"frames_decoded":$frames,"frames_presented":$frames,
           "audio_packets_received":8,"video_queue_age_us":1200,"decoder_name":"private-decoder",
           "reception":{"width":1280,"height":720,"round_trip_ms":28,"packet_loss_percent":2.5}}}
    """.trimIndent()

    @Test fun normalStatisticsAreSampledAndFailureCapturesFinalCountersImmediately() {
        val output = mutableListOf<Pair<String, Boolean>>()
        var now = 0L
        val log = RemoteMediaLog({ line, durable -> output += line to durable }, { now })
        log.completed("media.snapshot", snapshot())
        now = 1000
        log.completed("media.snapshot", snapshot(frames = 60))
        assertEquals(1, output.count { it.first.startsWith("remote.media.statistics") })
        now = 5000
        log.completed("media.snapshot", snapshot(frames = 150))
        val error = """{"code":"native_failure","stage":"input","upstream_code":-1,"retryable":false,"detail":"secret-detail"}"""
        now = 5100
        log.completed("media.snapshot", snapshot("stopping", error, 155))
        assertEquals(3, output.count { it.first.startsWith("remote.media.statistics") })
        assertTrue(output.any { it.first.contains("code=native_failure stage=input upstream_code=-1") && it.second })
        assertTrue(output.last().first.contains("frames_presented=155"))
        assertTrue(output.last().second)
        assertFalse(output.toString().contains("secret-detail"))
        assertFalse(output.toString().contains("private-peer"))
        assertFalse(output.toString().contains("private-decoder"))
    }

    @Test fun newMediaTargetGetsImmediateObservation() {
        val output = mutableListOf<String>()
        val log = RemoteMediaLog({ line, _ -> output += line }, { 1000 })
        log.completed("media.snapshot", snapshot())
        log.completed("media.snapshot", snapshot().replace("\"media_id\":12", "\"media_id\":13"))
        assertEquals(2, output.count { it.startsWith("remote.media.statistics") })
    }

    @Test fun errorAndCloseEventsKeepOrderAndAreNotRepeatedByPolling() {
        val output = mutableListOf<Pair<String, Boolean>>()
        val log = RemoteMediaLog({ line, durable -> output += line to durable })
        val page = """{"next_after_seq":9,"gap":false,"events":[
          {"seq":7,"context":{"media_id":12,"generation":2},"event":{"kind":"error","error":{"code":"transport_closed","stage":"negotiation","upstream_code":-100,"detail":"private"}}},
          {"seq":8,"context":{"media_id":12,"generation":2},"event":{"kind":"closed","reason":"transport_lost"}},
          {"seq":9,"context":{"media_id":12,"generation":2},"event":{"kind":"statistics","statistics":{"frames_presented":33}}}]}"""
        repeat(3) { log.completed("media.events", page) }
        assertEquals(2, output.size)
        assertTrue(output[0].first.contains("seq=7"))
        assertTrue(output[0].first.contains("upstream_code=-100"))
        assertTrue(output[1].first.contains("reason=transport_lost"))
        assertTrue(output.all { it.second })
        assertFalse(output.toString().contains("private"))
    }

    @Test fun failedInputRecordsStructuredFailureWithoutInputContent() {
        val output = mutableListOf<String>()
        val log = RemoteMediaLog({ line, _ -> output += line })
        val payload = """{"media_id":12,"generation":2,"events":[{"kind":"utf8_text","text":"private-password"}]}"""
        val error = IllegalStateException("""code=queue_full, detail={"schema_version":1,"error":{"code":"queue_full","stage":"input","retryable":true,"upstream_code":-24,"detail":"private-token"}}""")
        log.failed("media.input", payload, error)
        val line = output.single()
        assertTrue(line.contains("operation=media.input media_id=12 generation=2 code=queue_full stage=input upstream_code=-24 retryable=true input_count=1"))
        assertFalse(line.contains("private-"))
        assertFalse(line.contains("utf8_text"))
    }

    @Test fun ffiAndLocalExceptionsRetainTheirErrorCodes() {
        assertEquals("invalid_state", IllegalStateException("code=invalid_state, detail=隧道已经初始化").diagnosticFailure())
        assertEquals("queue_full", IllegalStateException("queue_full: 输入队列已满").diagnosticFailure())
        assertEquals("cancelled", CancellationException("secret").diagnosticFailure())
        assertEquals("IllegalStateException", IllegalStateException("secret token=private").diagnosticFailure())
    }

    @Test fun terminalHealthIsDurableDeduplicatedAndExcludesUnknownFields() {
        val output = mutableListOf<Pair<String, Boolean>>()
        val log = RemoteConnectionLog { line, durable -> output += line to durable }
        val reply = """{"status":"media_terminated","state":"expired","error":"authorization_expired","diagnostics":{
            "end_reason":"identity_refresh_timeout","heartbeat_sent":3,"heartbeat_received":3,"heartbeat_acknowledged":2,
            "identity_age_ms":3001,"identity_timeouts":2,"secret":"private","ack_age_ms":"private-address",
            "video":{"video_ts_rx":512,"video_local_tx":510,"video_rx_full":1,"video_rx_expired":1,"peer":"private-peer"}}}"""
        log.completed("tailnet.cancel", reply)
        repeat(3) { log.completed("tailnet.get", reply) }
        val health = output.single { it.first.startsWith("remote.tailnet.health") }
        assertTrue(health.second)
        assertTrue(health.first.contains("end_reason=identity_refresh_timeout"))
        assertTrue(health.first.contains("identity_timeouts=2"))
        assertTrue(health.first.contains("video_ts_rx=512 video_local_tx=510 video_rx_full=1 video_rx_expired=1"))
        assertFalse(output.toString().contains("private"))
    }

    @Test fun eventGapIsRecordedOncePerCursor() {
        val output = mutableListOf<String>()
        val log = RemoteMediaLog({ line, _ -> output += line })
        repeat(3) { log.completed("media.events", """{"next_after_seq":80,"gap":true,"events":[]}""") }
        assertEquals(listOf("remote.media.events_gap next_seq=80"), output)
    }
}
