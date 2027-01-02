// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopSingleInstanceTest {
    @Test
    fun exclusiveLockPreventsDuplicateDesktopInstancesAndReleasesCleanly() {
        val dir = Files.createTempDirectory("oreach-single-instance")
        try {
            val first = DesktopSingleInstance.tryAcquire(dir, signalExisting = false)
            assertNotNull(first)
            try {
                assertNull(DesktopSingleInstance.tryAcquire(dir, signalExisting = false))
            } finally {
                first.close()
            }
            val reopened = DesktopSingleInstance.tryAcquire(dir, signalExisting = false)
            assertNotNull(reopened)
            reopened.close()
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
