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
            assertTrue(entries.getValue("README.txt").contains("remote-session.log"))
            assertTrue(entries.getValue("README.txt").contains("整个 ZIP"))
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

    @Test fun remoteTimelineKeepsFirstFrameAndClosureThroughLogcatRotation() {
        val root = Files.createTempDirectory("oreach-remote-log").toFile()
        try {
            val files = DiagnosticFiles(root, limit = 300)
            val log = RemoteConnectionLog(files::append)
            val connect = requireNotNull(log.begin("connect", "{}"))
            log.completed(connect, """{"status":"media_pending","source":"tailscale","peer_id":"peer-private"}""")
            val poll = requireNotNull(log.begin("tailnet_media", """{"op":"get"}"""))
            repeat(3) { log.completed(poll, """{"status":"media_authorized","state":"active"}""") }
            files.append("remote.media.first_frame session=1")
            repeat(10) { files.append("logcat " + "x".repeat(120)) }
            log.completed(poll, """{"status":"media_terminated","state":"closed","error":{"code":"transport_closed","detail":"secret detail"}}""")
            val output = ByteArrayOutputStream()
            DiagnosticFiles(root).export(output, "build=test")
            val entries = linkedMapOf<String, String>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                }
            }
            val timeline = listOfNotNull(entries["remote-session-previous.log"], entries["remote-session.log"]).joinToString("\n")
            assertTrue(timeline.contains("remote.connect.begin"))
            assertTrue(timeline.contains("remote.media.first_frame"))
            assertTrue(timeline.contains("state=closed code=transport_closed"))
            assertEquals(1, timeline.lineSequence().count { it.contains("status=media_authorized") })
            assertFalse(timeline.contains("peer-private"))
            assertFalse(timeline.contains("secret detail"))
        } finally { root.deleteRecursively() }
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
