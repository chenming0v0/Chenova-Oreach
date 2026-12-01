// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** 编号来自同一次begin返回值，首轮和重连都必须与持久化证据一致。 */
class CloudRegistrationDiagnosticsTest {
    @Test fun beginReturnsThePersistedAttemptForEachRound() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "registration-diagnostics-${System.nanoTime()}").apply { mkdirs() }
        try {
            val diagnostics = CloudRegistrationDiagnostics(directory)
            assertEquals(0, diagnostics.attemptNumber)
            for (expected in 1..2) {
                val attempt = diagnostics.begin()
                assertEquals(expected, attempt)
                assertEquals(attempt, diagnostics.attemptNumber)
                val attempts = JSONObject(File(directory, "registration.json").readText()).getJSONArray("attempts")
                assertEquals(expected, attempts.length())
                assertEquals(attempt, attempts.getJSONObject(expected - 1).getInt("attempt"))
                diagnostics.registered()
            }
        } finally {
            File(directory, "registration.json").delete()
            directory.delete()
        }
    }
}
