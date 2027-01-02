// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.StreamPreference
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.ui.integration.UiAction
import io.github.chenming0v0.oreach.ui.integration.UiResult
import io.github.chenming0v0.oreach.ui.integration.UiSnapshot
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeMotionSettings
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Image
import org.junit.Test
import java.awt.Font
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Temporary CI evidence: production controls/theme rendered by offscreen Skia, not a device or a stream. */
class CodecSettingsRenderTest {
    private val labels = listOf("自动", "AV1", "H.265", "H.264")
    private val explanation = "自动依次尝试 AV1、H.265 和 H.264。连接前双方不支持所选格式时，会改用兼容格式。"

    @Test fun desktopLight() = render("desktop-light-1200x759", 1200, 759, phone = false, dark = false)
    @Test fun phoneDark() = render("phone-dark-390x844", 390, 844, phone = true, dark = true)
    @Test fun compactPhoneLight() = render("phone-light-320x640", 320, 640, phone = true, dark = false)

    @Test fun bundledFontCoversCodecControls() = runTest {
        val face = Res.readBytes("font/noto_sans_sc_ui.ttf").inputStream().use {
            Font.createFont(Font.TRUETYPE_FONT, it)
        }
        assertEquals(-1, face.canDisplayUpTo("视频格式目标帧率预设画质自定义码率" + labels.joinToString("") + explanation))
    }

    private fun render(name: String, width: Int, height: Int, phone: Boolean, dark: Boolean) =
        runDesktopComposeUiTest(width = width, height = height) {
            // No peer, authorization, capability offer or simulated streaming state is created.
            // The only mutable value is the local default preference saved by the real editor.
            var snapshot by mutableStateOf(UiSnapshot())
            val state = PreconnectStreamConfigurationState(
                snapshot = { snapshot }, target = null, available = { true }, refresh = {},
                dispatch = { action, complete ->
                    check(action is UiAction.SaveNextStreamConfiguration)
                    check(action.deviceKey == null)
                    val configuration = snapshot.media.streamConfiguration
                    val saved = action.value.copy(revision = configuration.nextPreference.revision + 1)
                    snapshot = snapshot.copy(media = snapshot.media.copy(streamConfiguration = configuration.copy(
                        nextPreference = saved, defaultPreference = saved,
                    )))
                    complete(UiResult.Completed("已保存本地偏好"))
                },
            )
            setContent {
                CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true, decorations = false)) {
                    OreachTheme(dark = dark, popupHost = false) {
                        Box(Modifier.fillMaxSize().background(OreachTheme.colors.bg), contentAlignment = Alignment.Center) {
                            Box(Modifier.widthIn(max = 560.dp).background(OreachTheme.colors.dialog)) {
                                PreconnectStreamConfiguration(state, phone = phone)
                            }
                        }
                    }
                }
            }
            runOnIdle {
                assertNull(state.preference.codec)
                assertNull(snapshot.media.authorization)
                assertNull(snapshot.media.streamConfiguration.attempt)
            }
            assertControls("自动")
            capture("$name-auto", width, height)
            for ((label, codec) in listOf("AV1" to "av1", "H.265" to "hevc", "H.264" to "h264")) {
                onNodeWithContentDescription(label).performClick()
                runOnIdle { assertEquals(codec, state.preference.codec) }
                assertControls(label)
                capture("$name-$codec", width, height)
            }
            // Invoke the same editor operation used by both production dialog reset buttons.
            runOnIdle { state.restoreDefaults() }
            runOnIdle { assertEquals(StreamPreference().codec, state.preference.codec) }
            assertControls("自动")
            capture("$name-restored-auto", width, height)
        }

    private fun ComposeUiTest.assertControls(selected: String) {
        val root = onAllNodes(isRoot()).onFirst().fetchSemanticsNode().boundsInRoot
        fun fullyVisible(node: SemanticsNodeInteraction) {
            node.assertIsDisplayed()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.left >= root.left && bounds.top >= root.top &&
                bounds.right <= root.right && bounds.bottom <= root.bottom,
                "Codec setting is clipped: $bounds outside $root")
        }
        for (text in listOf("视频格式", explanation, "目标帧率", "预设画质", "自定义码率")) {
            fullyVisible(onNodeWithText(text))
        }
        for (label in labels) {
            val option = onNodeWithContentDescription(label).assertIsEnabled()
            fullyVisible(option)
            if (label == selected) option.assertIsSelected() else option.assertIsNotSelected()
        }
    }

    private fun ComposeUiTest.capture(name: String, width: Int, height: Int) {
        val directory = System.getenv("OREACH_CODEC_SCREENSHOTS")?.takeIf { it.isNotBlank() } ?: return
        val root = File(directory)
        require(root.isAbsolute) { "OREACH_CODEC_SCREENSHOTS must be an absolute output directory" }
        val bitmap = onAllNodes(isRoot()).onFirst().captureToImage()
        assertEquals(width, bitmap.width)
        assertEquals(height, bitmap.height)
        root.mkdirs()
        val output = File(root, "$name.png")
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { output.writeBytes(it.bytes) }
        }
        assertTrue(output.length() > 0)
    }
}
