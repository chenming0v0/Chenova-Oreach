// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import org.junit.Test
import java.util.UUID

class FormalMediaHostTest {
    @Test fun formalPhoneAppCaptureInputAndRestart() {
        val harness = ProductionHostDeviceHarness(formal = true)
        try {
            var previousCapture = 0L
            repeat(2) {
                val consent = harness.consent(true)
                check(consent.ready && consent.captureId > 0 && consent.captureId != previousCapture)
                check(consent.inputAvailable && consent.inputMappable) { consent.inputDetail }
                check(consent.captureWidth == consent.displayWidth && consent.captureHeight == consent.displayHeight)
                previousCapture = consent.captureId
                val nonce = UUID.randomUUID().toString()
                val stream = harness.streamFor(nonce, 31_000)
                check(stream.captureSource == "android_media_projection" && stream.clientDecodeSource == "moonlight_common_c")
                check(stream.nonceSeenOnClient == nonce && stream.renderedDurationMs >= 30_000)
                check(stream.renderedFrameIndices.size >= 3 && stream.renderedFrameIndices.zipWithNext().all { (a, b) -> b > a })
                check(stream.buttonChangedViaGameStream && stream.textChangedViaGameStream)
                val stopped = harness.stop()
                check(stopped.closed && stopped.oldCaptureRejected && stopped.oldGenerationInputRejected)
            }
            harness.saveFormalRounds()
        } finally { harness.close() }
    }
}
