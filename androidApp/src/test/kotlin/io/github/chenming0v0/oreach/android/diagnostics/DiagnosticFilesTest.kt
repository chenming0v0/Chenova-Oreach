// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipInputStream
import org.junit.Test
import org.junit.Assert.*

class DiagnosticFilesTest {
    @Test fun crashStackSurvivesReopenAndExportsWithDeviceInfo() {
        val root = Files.createTempDirectory("oreach-diagnostics").toFile()
        try {
            val files = DiagnosticFiles(root)
            files.append("tailscale.browser.login_clicked")
            files.append("crash.uncaught\njava.lang.IllegalStateException: example\n at example.Auth.open(Auth.kt:42)", durable = true)
            val reopened = DiagnosticFiles(root)
            assertTrue(reopened.hasLogs())
            val output = ByteArrayOutputStream()
            reopened.export(output, "build=test")
            val entries = linkedMapOf<String, String>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                }
            }
            assertEquals("build=test", entries["device.txt"])
            assertTrue(entries.getValue("events.log").contains("Auth.kt:42"))
            assertTrue(entries.getValue("events.log").contains("tailscale.browser.login_clicked"))
        } finally { root.deleteRecursively() }
    }

    @Test fun credentialsAndAuthorizationLinksAreRedactedButStackRemains() {
        val input = "https://login.tailscale.com/a/private?token=abc tskey-auth-abc123 password=hunter2 \"token\":\"jwt-private\" Authorization: Bearer secret.jwt.value\n at Auth.kt:42"
        val output = redactDiagnostic(input)
        listOf("/a/private", "hunter2", "abc123", "jwt-private", "secret.jwt.value").forEach { assertFalse(it, output.contains(it)) }
        assertTrue(output.contains("Auth.kt:42"))
    }

    @Test fun rotationKeepsBoundedCurrentAndPreviousLogs() {
        val root = Files.createTempDirectory("oreach-log-rotation").toFile()
        try {
            val files = DiagnosticFiles(root, limit = 100)
            repeat(20) { files.append("event=$it " + "x".repeat(80)) }
            assertEquals(setOf("events.log", "events-previous.log"), root.listFiles()!!.map { it.name }.toSet())
            assertTrue(root.listFiles()!!.sumOf { it.length() } < 500)
            assertTrue(root.resolve("events.log").readText().contains("event=19"))
        } finally { root.deleteRecursively() }
    }
}
