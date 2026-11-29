// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import io.github.chenming0v0.oreach.android.media.CloudMediaFixtureActivity
import io.github.chenming0v0.oreach.android.media.host.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class ProductionHostDeviceHarness : HostDeviceHarness {
    private val ui = CloudMediaUi()
    private var fixture: ActivityScenario<CloudMediaFixtureActivity>? = null
    private var attempt = ""
    private var previous = io.github.chenming0v0.oreach.android.media.MediaUiState()
    private fun approvedPermissionWait() {
        val peer = ui.args.getString("mediaPeerKey") ?: error("缺少另一端真实身份 mediaPeerKey")
        attempt = UUID.randomUUID().toString()
        ui.open()
        ui.connect(true, peer, ready = {
            val identity = runBlocking { JSONObject(ui.app.native.request("info", "{}")) }
            File(ui.directory, "request-ready.json").writeText(JSONObject().put("attempt", attempt)
                .put("device_id", identity.getString("device_id")).toString())
        })
        ui.await("批准后真实录屏入口") { ui.app.media.state.value.phase == "awaiting_permission" }
    }
    override fun consent(approve: Boolean): HostConsentObservation {
        approvedPermissionWait()
        ui.projection(approve)
        if (!approve) {
            val until = SystemClock.elapsedRealtime() + 10_000
            while (ui.app.media.state.value.failure == null && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100)
            val state = ui.app.media.state.value
            return HostConsentObservation(state.failure?.startsWith("permission_denied:") == true, false, state.captureId)
        }
        ui.await("真实 host listener 与采集准备", 30_000) {
            val state = ui.app.media.state.value
            state.captureId > 0 && state.snapshot.isNotEmpty() && !JSONObject(state.snapshot).isNull("route")
        }
        previous = ui.app.media.state.value
        return HostConsentObservation(false, true, previous.captureId)
    }
    override fun streamFor(nonce: String, durationMs: Long): HostStreamObservation {
        check(durationMs >= 30_000)
        fixture?.close()
        if (ui.args.getString("audio") == "true") {
            ui.instrumentation.context.assets.open("media/tone.wav").use { input ->
                File(ui.directory, "tone.wav").outputStream().use { output -> input.copyTo(output) }
            }
        }
        fixture = ActivityScenario.launch(Intent(ui.context, CloudMediaFixtureActivity::class.java)
            .putExtra("nonce", nonce).putExtra("audio", ui.args.getString("audio") == "true"))
        val source = File(ui.directory, "fixture.json")
        ui.await("真实动态窗口布局", 5000) { source.exists() && JSONObject(source.readText()).optString("nonce") == nonce }
        source.writeText(JSONObject(source.readText()).put("attempt", attempt).toString())
        var observed: JSONObject? = null
        ui.await("真实客户端返回画面", durationMs + 30_000) {
            observed = runCatching { JSONObject(File(ui.directory, "client-observation.json").readText()) }.getOrNull()
            observed?.optString("attempt") == attempt && observed?.optString("nonce") == nonce
        }
        val result = requireNotNull(observed)
        check(result.getString("source") == "client_rendered_pixels")
        val samples = result.getJSONArray("samples")
        val host = JSONObject(File(ui.directory, "host-observation.json").readText())
        check(host.getString("nonce") == nonce && host.getString("source") == "host_application_observation")
        val text = "media-$nonce"
        File(ui.evidence, "client-observation.json").writeText(result.toString())
        File(ui.evidence, "host-observation.json").writeText(host.toString())
        val capture = ui.app.media.state.value
        if (ui.args.getString("audio") == "true") {
            check(capture.audioCaptured >= 48_000 && capture.audioSource != "none") { "真实系统音频采集未增长" }
        } else check(capture.audioCaptured == 0L && capture.audioSource == "none") { "静音模式不应报告系统采集" }
        File(ui.evidence, "host-statistics.json").writeText(JSONObject(capture.snapshot).getJSONObject("statistics").toString())
        return HostStreamObservation("android_media_projection", result.getString("decode_source"), result.getString("nonce"),
            (0 until samples.length()).map { samples.getJSONObject(it).getLong("frame_index") },
            samples.getJSONObject(samples.length() - 1).getLong("monotonic_ms") - samples.getJSONObject(0).getLong("monotonic_ms"),
            host.getInt("clicks") > 0 && result.getInt("clicks") > 0,
            host.getString("text") == text && result.getInt("text_hash") == text.hashCode(), ui.evidence.absolutePath)
    }
    override fun stop(): HostStopObservation {
        val old = previous
        val auth = ui.app.media.state.value.authorization
        val oldId = ui.app.media.authorizationForVerification()
        val bridge = ui.app.media.captureForVerification()
        runBlocking { ui.app.media.state.value.authorization?.let { auth ->
            ui.app.mediaPort.interrupt(auth); ui.app.sessions.request("disconnect", "{}"); ui.app.mediaPort.release(auth)
        } }
        if (auth != null) check(runCatching { ui.app.mediaBindings.takeRoute(auth) }.isFailure) { "旧session仍可领取route" }
        if (oldId != null) check(!ui.app.native.call { it.androidMediaIsAuthorized(oldId, old.mediaId.toULong(), old.generation.toULong(), it.platformToken()) })
        val registryRejected = runCatching {
            ui.app.native.call { engine ->
                // 再次注销旧编号必须由同一真实 registry 返回 stale_handle。
                io.github.chenming0v0.oreach.android.media.RegistryNative.unregister(engine.platformToken().toLong(), old.captureId, true)
            }
        }.exceptionOrNull()?.message?.contains("-7") == true
        val staleInput = bridge != null && !bridge.input(old.mediaId, old.generation, 1, 0.5, 0.5, 0, byteArrayOf())
        if (old.snapshot.isNotEmpty()) {
            val ports = JSONObject(old.snapshot).getJSONObject("route").getJSONObject("endpoint").getJSONObject("ports")
            for (name in listOf("http", "https", "rtsp")) java.net.ServerSocket().use {
                it.reuseAddress = true; it.bind(java.net.InetSocketAddress("127.0.0.1", ports.getInt(name)))
            }
            for (name in listOf("video", "control", "audio")) java.net.DatagramSocket(null).use {
                it.bind(java.net.InetSocketAddress("127.0.0.1", ports.getInt(name)))
            }
        }
        ui.await("录屏前台服务退出", 5000) {
            @Suppress("DEPRECATION")
            val running = ui.context.getSystemService(android.app.ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            running.none { it.service.className == ProjectionService::class.java.name }
        }
        File(ui.evidence, "stop.json").writeText(JSONObject().put("old_capture_rejected", registryRejected)
            .put("old_generation_input_rejected", staleInput).put("ports_released", true).toString())
        fixture?.close(); fixture = null
        return HostStopObservation(ui.app.media.state.value.phase == "closed", registryRejected, staleInput)
    }
    override fun duplicateRouteAndContextAreRejected(): Boolean {
        val auth = requireNotNull(ui.app.media.state.value.authorization)
        val id = requireNotNull(ui.app.media.authorizationForVerification())
        val state = ui.app.media.state.value
        val rejected = runCatching { ui.app.mediaBindings.takeRoute(auth) }.isFailure
        val valid = ui.app.native.call { it.androidMediaIsAuthorized(id, state.mediaId.toULong(), state.generation.toULong(), it.platformToken()) }
        val wrongToken = ui.app.native.call { !it.androidMediaIsAuthorized(id, state.mediaId.toULong(), state.generation.toULong(), it.platformToken() xor 1uL) }
        val wrongGeneration = ui.app.native.call { !it.androidMediaIsAuthorized(id, state.mediaId.toULong(), state.generation.toULong() + 1uL, it.platformToken()) }
        val duplicateStart = runCatching { ui.app.mediaBindings.startMedia(id,
            io.github.chenming0v0.oreach.android.media.hostOptions(state.captureId, false, false), null) }.isFailure
        File(ui.evidence, "authorization-boundary.json").writeText(JSONObject().put("real_context_authorized", valid)
            .put("duplicate_route_rejected", rejected).put("duplicate_start_rejected", duplicateStart)
            .put("wrong_token_rejected", wrongToken).put("wrong_generation_rejected", wrongGeneration).toString())
        return valid && rejected && wrongToken && wrongGeneration && duplicateStart
    }
    override fun cancelPendingPermissionAndCheck(): Boolean {
        approvedPermissionWait()
        val auth = requireNotNull(ui.app.media.state.value.authorization)
        val id = requireNotNull(ui.app.media.authorizationForVerification())
        ui.openProjection()
        val start = SystemClock.elapsedRealtime()
        runBlocking { ui.app.mediaPort.interrupt(auth) }
        check(SystemClock.elapsedRealtime() - start < 2000) { "取消被启动等待阻塞" }
        runBlocking { ui.app.sessions.request("disconnect", "{}"); ui.app.mediaPort.release(auth) }
        // 真正的系统弹窗在取消后返回成功，也不能重新启动前台采集。
        ui.answerProjection(true)
        ui.instrumentation.waitForIdleSync()
        SystemClock.sleep(1000)
        val oldRejected = !ui.app.native.call { it.androidMediaIsAuthorized(id, 0uL, 0uL, it.platformToken()) }
        val reuseRejected = runBlocking { runCatching { ui.app.mediaPort.start(auth) }.isFailure }
        File(ui.evidence, "permission-cancel.json").writeText(JSONObject().put("old_session_rejected", oldRejected)
            .put("repeat_start_rejected", reuseRejected).put("capture_id", ui.app.media.state.value.captureId).toString())
        return oldRejected && reuseRejected && ui.app.media.state.value.captureId == 0L
    }
    override fun rotateAndObserveReconsent(): Boolean {
        ui.scenario!!.onActivity { it.requestedOrientation = if (it.resources.configuration.orientation == 2)
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        ui.await("旋转撤销录屏", 15_000) { ui.app.media.state.value.phase == "closed" }
        return ui.app.media.state.value.captureId == 0L
    }
    override fun reuseConsumedConsentIsRejected(): Boolean {
        // 生产桥只消费一次 Projection；重复 prepare 在创建第二个 VirtualDisplay 前拒绝。
        val bridge = ui.app.media.captureForVerification() ?: error("没有已消费的真实录屏桥")
        return runCatching { bridge.prepare(1, previous.mediaId, previous.generation, false, false) }
            .exceptionOrNull()?.message?.contains("只能使用一次") == true
    }
    override fun disableAccessibilityAndSendInput(): Boolean {
        val service = ui.app.media.accessibilityForVerification() ?: error("无障碍尚未由系统启用")
        ui.instrumentation.runOnMainSync { service.disableSelf() }
        command("input_after_accessibility_revoked")
        ui.await("无障碍撤销后的真实远端输入失败", 15_000) {
            ui.app.media.state.value.snapshot.takeIf { it.isNotEmpty() }?.let { !JSONObject(it).isNull("error") } == true
        }
        return true
    }
    override fun disconnectAndAwaitClosed(): HostStopObservation = stop()
    override fun observeProtectedContent(): Boolean {
        val nonce = UUID.randomUUID().toString()
        fun show(secure: Boolean) {
            fixture?.close()
            fixture = ActivityScenario.launch(Intent(ui.context, CloudMediaFixtureActivity::class.java)
                .putExtra("nonce", nonce).putExtra("protected", secure))
            val source = File(ui.directory, "fixture.json")
            ui.await("受保护窗口布局", 5000) {
                runCatching { JSONObject(source.readText()).let { it.getString("nonce") == nonce && it.getBoolean("protected") == secure } }.getOrDefault(false)
            }
            source.writeText(JSONObject(source.readText()).put("attempt", attempt).toString())
            SystemClock.sleep(1500)
        }
        show(false)
        check(command("protected_before").getBoolean("baseline_seen"))
        show(true)
        return command("protected_after").getBoolean("protected_observed")
    }
    private fun command(kind: String): JSONObject {
        val id = UUID.randomUUID().toString()
        File(ui.directory, "peer-command.json").writeText(JSONObject().put("attempt", attempt).put("id", id).put("command", kind).toString())
        var result: JSONObject? = null
        ui.await("真实客户端 $kind", 15_000) {
            result = runCatching { JSONObject(File(ui.directory, "peer-observation.json").readText()) }.getOrNull()
            result?.optString("attempt") == attempt && result?.optString("id") == id
        }
        return requireNotNull(result)
    }
    override fun close() {
        try { runBlocking { ui.app.media.state.value.authorization?.let { auth ->
            ui.app.mediaPort.interrupt(auth); ui.app.sessions.request("disconnect", "{}"); ui.app.mediaPort.release(auth)
        } } } finally { fixture?.close(); ui.close() }
    }
}
