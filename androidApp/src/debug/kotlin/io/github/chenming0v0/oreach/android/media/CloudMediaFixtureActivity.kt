// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.AtomicFile
import android.view.View
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 仅 debug 云端夹具：绘制真实动态窗口，输入结果仅由 Android 控件监听器记录。 */
class CloudMediaFixtureActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val paint = Paint()
    private var frame = 0
    private var clicks = 0
    private var observed = ""
    private lateinit var nonce: String
    private lateinit var marker: View
    private lateinit var button: Button
    private lateinit var text: EditText
    private var player: MediaPlayer? = null
    private val directory get() = File(filesDir, "media-fixture").apply { mkdirs() }
    private val ticker = object : Runnable {
        override fun run() { frame++; marker.invalidate(); main.postDelayed(this, 33) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nonce = intent.getStringExtra("nonce") ?: error("缺少真实媒体验收 nonce")
        UUID.fromString(nonce)
        if (intent.getBooleanExtra("protected", false)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        root.addView(TextView(this).apply { setTextColor(Color.BLACK); text = "Oreach 云端真实采集 $nonce" })
        marker = object : View(this) {
            override fun onDraw(canvas: Canvas) {
                val bits = bits()
                for (i in 0 until 256) {
                    paint.color = if (bits[i] == '1') Color.WHITE else Color.BLACK
                    val x = i % 16; val y = i / 16
                    canvas.drawRect(x * width / 16f, y * height / 16f, (x + 1) * width / 16f, (y + 1) * height / 16f, paint)
                }
            }
        }
        root.addView(marker, LinearLayout.LayoutParams(-1, 0, 1f))
        button = Button(this).apply {
            text = "远端点击计数 0"; setOnClickListener { clicks++; text = "远端点击计数 $clicks"; record() }
        }
        text = EditText(this).apply {
            hint = "等待 GameStream 文本"; setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { observed = s.toString(); record() }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(button); root.addView(text); setContentView(root)
        // 只聚焦普通编辑节点；真正修改内容必须经网络输入完成。
        text.requestFocus()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        root.post { record(); metadata(); main.post(ticker) }
        if (intent.getBooleanExtra("audio", false)) {
            val source = File(directory, "tone.wav"); check(source.isFile) { "缺少允许捕获的真实播放音源 tone.wav" }
            player = MediaPlayer().apply {
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                if (android.os.Build.VERSION.SDK_INT >= 29) attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL)
                setAudioAttributes(attributes.build()); setDataSource(source.absolutePath); isLooping = true; prepare(); start()
            }
        }
    }
    private fun bits(): String {
        val uuid = UUID.fromString(nonce)
        fun binary(value: Long, count: Int) = (count - 1 downTo 0).joinToString("") { if ((value ushr it) and 1L == 1L) "1" else "0" }
        return binary(0x67A5, 16) + binary(uuid.mostSignificantBits, 64) + binary(uuid.leastSignificantBits, 64) +
            binary(frame.toLong(), 32) + binary(clicks.toLong(), 16) + binary(observed.hashCode().toLong(), 32) + "0".repeat(32)
    }
    private fun record() = save("host-observation.json", JSONObject().put("nonce", nonce).put("source", "host_application_observation")
        .put("clicks", clicks).put("text", observed).put("monotonic_ms", SystemClock.elapsedRealtime()))
    private fun metadata() {
        val metrics = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(it) }
        val scale = minOf(1280.0 / metrics.widthPixels, 720.0 / metrics.heightPixels)
        val dx = (1280 - metrics.widthPixels * scale) / 2; val dy = (720 - metrics.heightPixels * scale) / 2
        fun rect(view: View): JSONArray {
            val pos = IntArray(2); view.getLocationOnScreen(pos)
            return JSONArray(listOf((dx + pos[0] * scale) / 1280, (dy + pos[1] * scale) / 720,
                view.width * scale / 1280, view.height * scale / 720))
        }
        save("fixture.json", JSONObject().put("nonce", nonce).put("marker", rect(marker)).put("button", rect(button))
            .put("text", rect(text)).put("expected_text", "media-$nonce").put("audio", intent.getBooleanExtra("audio", false))
            .put("protected", intent.getBooleanExtra("protected", false)))
    }
    private fun save(name: String, value: JSONObject) {
        val target = AtomicFile(File(directory, name)); val stream = target.startWrite()
        try { stream.write(value.toString().toByteArray()); target.finishWrite(stream) }
        catch (failure: Exception) { target.failWrite(stream); throw failure }
    }
    override fun onDestroy() { main.removeCallbacks(ticker); player?.release(); super.onDestroy() }
}
