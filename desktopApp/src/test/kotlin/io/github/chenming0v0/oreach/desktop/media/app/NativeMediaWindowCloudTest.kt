// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.chenming0v0.oreach.desktop.*
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import kotlin.test.*

/** 两台真实云端Windows分别执行host/client；共享目录只交换测试邀请与屏障。 */
class NativeMediaWindowCloudTest {
    @get:Rule val compose = createComposeRule()
    private fun env(name: String) = requireNotNull(System.getenv(name)) { "缺少云端参数 $name" }
    private lateinit var exchange: Path
    private lateinit var output: Path
    private fun publish(name: String, value: String) {
        val temp = Files.createTempFile(exchange, ".exchange-", ".tmp")
        Files.writeString(temp, value)
        Files.move(temp, exchange.resolve(name), StandardCopyOption.ATOMIC_MOVE)
    }
    private fun receive(name: String): String {
        val deadline = System.nanoTime() + 120_000_000_000L
        while (!Files.isRegularFile(exchange.resolve(name))) {
            check(System.nanoTime() < deadline) { "等待另一台云端设备超时：$name" }
            Thread.sleep(100)
        }
        return Files.readString(exchange.resolve(name))
    }
    private fun press(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick() }
    private fun type(tag: String, value: String) {
        val node = compose.onNodeWithTag(tag).performScrollTo()
        node.performTextClearance()
        node.performTextInput(value)
    }

    @Test fun realWindowApprovalCancellationPresentationAndReconnect() {
        assumeTrue(System.getenv("OREACH_MEDIA_APP_CLOUD") == "true")
        check(env("GITHUB_ACTIONS") == "true")
        check(!env("COMPUTERNAME").equals("hei1491", ignoreCase = true))
        check(!GraphicsEnvironment.isHeadless())
        val host = env("OREACH_MEDIA_ROLE") == "host"
        val role = if (host) "host" else "client"
        val other = if (host) "client" else "host"
        exchange = Path.of(env("OREACH_MEDIA_EXCHANGE")).toRealPath()
        output = Files.createDirectories(Path.of(env("OREACH_MEDIA_EVIDENCE")))
        val root = Path.of(env("OREACH_MEDIA_INSTALL_ROOT")).toRealPath()
        System.setProperty("oreach.install.root", root.toString())
        System.setProperty("oreach.native.dir", root.resolve("resources/native").toString())
        val paths = DesktopPaths.resolve(Path.of(env("OREACH_MEDIA_PRIVATE_DATA")))
        val secrets = DpapiSecretStore(paths.secrets)
        val engine = runBlocking { DesktopEnginePort.open(secrets, paths) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
        val controller = MediaSessionController(NativeMediaBackend(engine), engine.nativeLibrary, scope)
        try {
            assertNull(engine.mediaConfigurationError)
            compose.setContent {
                var opened by remember { mutableStateOf(false) }
                MiuixTheme(colors = darkColorScheme()) {
                    if (opened) MediaPanel(controller, engine.mediaConfigurationError) {}
                    else MediaButton("远程画面", "open-remote-media") { opened = true }
                }
            }
            compose.onNodeWithTag("open-remote-media").performClick()
            compose.waitUntil(30_000) { controller.identity.isNotEmpty() && controller.capabilities != null }
            publish("$role.identity", controller.identity)
            val peer = receive("$other.identity")
            if (host) press("media-role")
            type("media-peer-key", peer)
            if (host) {
                type("media-advertise", env("OREACH_MEDIA_ADVERTISE_IP"))
                val display = controller.capabilities!!.getValue("host").jsonObject.getValue("displays").jsonArray.first().jsonObject.text("display_id")!!
                press("media-display-$display")
                press("media-allow-input")
                // 无伙伴连接时，从可见入口创建并取消真实监听。
                compose.onNodeWithTag("media-connect").assertIsNotEnabled()
                press("media-confirm"); press("media-connect")
                compose.waitUntil(15_000) { controller.authorization?.invitation != null }
                press("media-stop")
                compose.waitUntil(15_000) { controller.canBegin }
                assertFalse(controller.observation.firstFrame)
            }
            var previousAuthorization: ULong? = null
            val rounds = mutableListOf<JsonObject>()
            for (round in 1..2) {
                if (!host) type("media-invitation", receive("round-$round.invitation"))
                compose.onNodeWithTag("media-connect").assertIsNotEnabled()
                press("media-confirm"); press("media-connect")
                if (host) {
                    compose.waitUntil(15_000) { controller.authorization?.invitation != null }
                    press("media-show-invite")
                    publish("round-$round.invitation", controller.authorization!!.invitation!!)
                    press("media-show-invite")
                }
                compose.waitUntil(90_000) {
                    check(controller.notice == null) { controller.notice.orEmpty() }
                    check(controller.observation.error == null) { controller.observation.error.orEmpty() }
                    if (host) controller.observation.phase == "host_active" else controller.observation.firstFrame
                }
                val id = controller.authorization!!.authorizationId
                assertNotEquals(previousAuthorization, id); previousAuthorization = id
                val firstCount = controller.observation.frames
                Thread.sleep(30_000)
                if (!host) assertTrue(controller.observation.frames > firstCount)
                val screenshot = output.resolve("$role-round-$round.png")
                val screen = Robot().createScreenCapture(Rectangle(Toolkit.getDefaultToolkit().screenSize))
                assertTrue(ImageIO.write(screen, "png", screenshot.toFile()))
                publish("$role-round-$round.presented", "ready")
                receive("$other-round-$round.presented")
                val actualFrames = controller.observation.frames
                press("media-stop")
                compose.waitUntil(20_000) { controller.canBegin && controller.lifecycle == null }
                assertEquals("closed", controller.observation.phase)
                publish("$role-round-$round.closed", "closed")
                receive("$other-round-$round.closed")
                rounds += buildJsonObject {
                    put("round", round); put("presented_frames", JsonPrimitive(actualFrames))
                    put("closed", true); put("surface_unregistered", controller.lifecycle == null)
                    put("screenshot", screenshot.fileName.toString())
                    put("screenshot_sha256", MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(screenshot)).joinToString("") { "%02x".format(it) })
                }
            }
            runBlocking(Dispatchers.Swing) { controller.stop() }
            engine.shutdown()
            Files.writeString(output.resolve("$role-result.json"), buildJsonObject {
                put("role", role); put("route", "manual_media_session_quic"); put("rounds", JsonArray(rounds))
                put("shutdown_media", true); put("audio", "muted"); put("os_input_feedback", "not_tested")
            }.toString())
        } finally {
            runBlocking(Dispatchers.Swing) { controller.stop() }
            engine.shutdown()
            scope.cancel()
        }
    }
}
