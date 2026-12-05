// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.media.AndroidStreamConfiguration
import io.github.chenming0v0.oreach.android.media.inputCapabilities
import io.github.chenming0v0.oreach.domain.StreamAttemptKey
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.domain.StreamPreference
import io.github.chenming0v0.oreach.domain.StreamStartAttempt
import io.github.chenming0v0.oreach.media.client.MoonlightCapabilities
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 用同次云端 Windows 被控端真实发布的 offer 驱动正式 Android 启动配置与输入映射。
 * 只证明两端 JSON/能力合同一致，不冒充 AVD 与 Windows 之间的实时画面、声音或输入传输。
 */
@RunWith(AndroidJUnit4::class)
class WindowsHostOfferConformanceTest {
    private fun offerDocument(): JSONObject {
        val arguments = InstrumentationRegistry.getArguments()
        arguments.getString("offerBase64")?.let { encoded ->
            return JSONObject(String(android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP), Charsets.UTF_8))
        }
        val external = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
            ?: error("应用外部目录不可用")
        val path = arguments.getString("offerFile") ?: File(external, "windows-host-offer.json").absolutePath
        val file = File(path)
        assertTrue("缺少同次云端 Windows 被控端 offer: $path", file.isFile)
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    @Test fun realWindowsHostOfferMatchesProductionStartAndInputContract() {
        val document = offerDocument()
        assertEquals(1, document.getInt("schema_version"))
        val offer = document.getJSONObject("offer")
        val endpoint = document.getJSONObject("endpoint")
        assertEquals("gamestream", offer.getString("protocol"))
        assertEquals("host", offer.getString("role"))
        assertEquals(endpoint.getInt("base_port"), offer.getInt("base_port"))
        assertEquals(endpoint.getString("address"), "127.0.0.1")
        assertEquals(offer.getString("server_certificate_sha256").length, 64)

        // Android 端真实消费的 host 能力：Windows 被控端必须开放桌面控制所需的输入。
        val capabilities = inputCapabilities(offer)
        assertTrue("Windows host 未开放绝对鼠标", capabilities.absoluteMouse)
        assertTrue("Windows host 未开放相对鼠标", capabilities.relativeMouse)
        assertTrue("Windows host 未开放鼠标按键", capabilities.mouseButtons)
        assertTrue("Windows host 未开放滚轮", capabilities.scroll)
        assertTrue("Windows host 未开放原始键盘", capabilities.rawKeyboard)
        assertTrue("Windows host 未开放文本输入", capabilities.text)
        assertTrue("云端 Windows 被控端应开放系统触摸通道", capabilities.touch)

        // 把真实 offer 送入正式启动配置校验；本机解码能力来自实际 MediaCodec 查询。
        val attempt = StreamStartAttempt(
            StreamAttemptKey(offer.getString("session_id"), offer.getString("generation").toULong(), 1),
            StreamPreference(),
        )
        val configuration = AndroidStreamConfiguration()
        val evidence = configuration.capability(
            attempt, offer, JSONArray(MoonlightCapabilities.modeEvidence()), System.currentTimeMillis())
        assertNull(StreamConfigurationPolicy.validateForStart(attempt.preference, evidence))
        assertTrue(evidence.modes.any { it.role == io.github.chenming0v0.oreach.domain.MediaRole.Host &&
            it.mode == io.github.chenming0v0.oreach.domain.StreamMode(1280, 720, 30) && it.unsupportedReason == null })

        val modes = offer.getJSONObject("audio").getJSONArray("modes")
        val stereo = (0 until modes.length()).any { modes.getString(it) == "stereo" }
        val options = JSONObject(StreamConfigurationPolicy.options(attempt.preference, stereo))
        assertEquals(1280, options.getInt("width"))
        assertEquals(720, options.getInt("height"))
        assertEquals(30, options.getInt("fps"))
        assertEquals(8000, options.getInt("bitrate_kbps"))
        assertEquals("h264", options.getString("codec"))
        assertEquals(8, options.getInt("bit_depth"))
        assertFalse(options.getBoolean("hdr"))
        assertEquals(1024, options.getInt("packet_size"))
        assertEquals(if (stereo) "stereo" else "muted", options.getString("audio"))

        // 与原生 validate_configuration 相同的 codec 能力约束：真实 host 必须容纳该请求。
        val codec = (0 until offer.getJSONArray("codecs").length())
            .map { offer.getJSONArray("codecs").getJSONObject(it) }
            .firstOrNull { it.getString("codec") == "h264" && (0 until it.getJSONArray("bit_depths").length())
                .any { depth -> it.getJSONArray("bit_depths").getInt(depth) == 8 } }
        assertNotNull("Windows host 未发布 H.264 8-bit 能力", codec)
        requireNotNull(codec)
        assertTrue(codec.getInt("max_width") >= 1280 && codec.getInt("max_height") >= 720 && codec.getInt("max_fps") >= 30)

        val display = offer.getJSONObject("display")
        assertTrue("display 必须是真实桌面尺寸", display.getInt("width") in 1..32767 && display.getInt("height") in 1..32767)

        // 真实 offer 的输入能力可直接驱动正式 mapper，生成发往 Moonlight 输入通道的按键批次。
        val batches = mutableListOf<String>()
        val mapper = ClientInputMapper { batches.add(it) }
        mapper.capabilities = capabilities
        mapper.session(offer.getInt("media_id").toLong(), offer.getInt("generation").toLong(), true)
        mapper.focus(true)
        assertTrue(mapper.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        val event = JSONObject(batches.single()).getJSONArray("events").getJSONObject(0)
        assertEquals("key", event.getString("kind"))
        assertEquals(0x41, event.getInt("virtual_key"))
        assertEquals("down", event.getString("action"))
    }
}
