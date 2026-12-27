// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.content.Intent

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import io.github.chenming0v0.oreach.android.media.CloudMediaFixtureActivity
import io.github.chenming0v0.oreach.android.media.host.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class ProductionHostDeviceHarness(private val formal: Boolean = false) : HostDeviceHarness {
    private val ui = CloudMediaUi(formal)
    private val formalRounds = JSONArray()
    private var formalRound = JSONObject()
    private var fixture: ActivityScenario<CloudMediaFixtureActivity>? = null
    private var attempt = ""
    private var previous = io.github.chenming0v0.oreach.android.media.MediaUiState()
    private var restoreNaturalOrientation = false
    private var observedCapture: HostCaptureBridge? = null
    private var configurationBudget: Int? = null
    private var configurationContext: JSONObject? = null
    internal fun expectStreamConfiguration(budget: Int) { configurationBudget = budget }
    internal fun configurationAttempt(): String = attempt
    private fun approvedPermissionWait() {
        val peer = ui.args.getString("mediaPeerKey") ?: error("缺少另一端真实身份 mediaPeerKey")
        attempt = UUID.randomUUID().toString()
        if (formal) formalRound = JSONObject().put("attempt", attempt)
        ui.open()
        ui.connect(true, peer, ready = {
            val identity = runBlocking { JSONObject(ui.app.native.request("info", "{}")) }
            File(ui.directory, "request-ready.json").writeText(JSONObject().put("attempt", attempt)
                .put("device_id", identity.getString("device_id")).apply {
                    configurationBudget?.let { put("stream_bitrate_kbps", it)
                        put("binding", io.github.chenming0v0.oreach.android.media.StreamConfigurationEvidence.binding())
                        put("case", ui.args.getString("streamCase")) }
                }.toString())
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
        return awaitCaptureReady()
    }
    override fun consentWithAudioDenied(): HostConsentObservation {
        check(android.os.Build.VERSION.SDK_INT >= 29) { "播放捕获录音权限要求 API29+" }
        approvedPermissionWait()
        ui.revokeRecordAudio()
        ui.projection(approve = true, requestAudio = true, allowAudioPermission = false, requestInput = true)
        return awaitCaptureReady()
    }
    override fun consentViewOnly(): HostConsentObservation {
        approvedPermissionWait()
        ui.projection(approve = true, requestAudio = ui.args.getString("audio") == "true", requestInput = false)
        return awaitCaptureReady()
    }
    private fun awaitCaptureReady(): HostConsentObservation {
        ui.await("真实 host listener 与采集准备", 30_000) {
            val state = ui.app.media.state.value
            state.captureId > 0 && state.snapshot.isNotEmpty() && !JSONObject(state.snapshot).isNull("route")
        }
        previous = ui.app.media.state.value
        configurationContext = io.github.chenming0v0.oreach.android.media.StreamConfigurationEvidence.context(ui.app)
        if (formal) formalRound = JSONObject().put("attempt", attempt).put("context", FormalMediaEvidence.context(ui))
            .put("capture_id", previous.captureId)
        val bridge = requireNotNull(ui.app.media.captureForVerification())
        observedCapture = bridge
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            ui.await("MediaProjection 系统确认捕获区域尺寸", 10_000) {
                val current = JSONObject(bridge.capabilityObservation())
                current.getInt("resize_callbacks") > 0 && current.getInt("capture_width") > 0 &&
                    current.getInt("capture_height") > 0
            }
        }
        val observed = JSONObject(bridge.capabilityObservation())
        saveStreamConfiguration("prepared", observed)
        if (formal) formalRound.put("consent", observed)
        return HostConsentObservation(
            permissionDenied = false,
            ready = true,
            captureId = previous.captureId,
            sdk = observed.getInt("sdk"),
            inputMappable = observed.getBoolean("input_mappable"),
            inputAvailable = observed.getBoolean("input_available"),
            audioCapture = observed.getBoolean("audio_capture"),
            captureWidth = observed.getInt("capture_width"),
            captureHeight = observed.getInt("capture_height"),
            displayWidth = observed.getInt("display_width"),
            displayHeight = observed.getInt("display_height"),
            rotationDegrees = observed.getInt("rotation_degrees"),
            resizeCallbacks = observed.getInt("resize_callbacks"),
            inputDetail = observed.getString("input_detail"),
            appDetail = previous.detail,
            virtualDisplayCreations = observed.getInt("virtual_display_creations"),
            virtualDisplayId = observed.getInt("virtual_display_id"),
        )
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
        ui.await("真实客户端返回画面", durationMs + if (formal) 90_000 else 30_000) {
            if (formal) FormalMediaEvidence.pollHost(ui, attempt)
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
        if (formal) formalRound.put("stream", result).put("host_observation", host)
        val capture = ui.app.media.state.value
        saveStreamConfiguration("streaming", JSONObject(requireNotNull(ui.app.media.captureForVerification()).capabilityObservation()))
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
        val bridge = ui.app.media.captureForVerification() ?: observedCapture
        if (formal) {
            val response = command("formal_stop")
            check(response.getBoolean("ui_stop") && response.getBoolean("surface_removed") && response.getBoolean("root_exited"))
            ui.await("正式客户端停止后的 host 回收", 30_000) {
                ui.app.media.state.value.phase == "closed" && ui.app.media.state.value.authorization == null
            }
        } else runBlocking { ui.app.media.state.value.authorization?.let { auth ->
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
        val staleInput = bridge != null && !bridge.input(old.mediaId, old.generation, 1, 0.5, 0.5, 0, 0, 0, 0, 0, 1.0, byteArrayOf())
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
        if (restoreNaturalOrientation) { ui.device.setOrientationNatural(); restoreNaturalOrientation = false }
        File(ui.evidence, "stop.json").writeText(JSONObject().put("old_capture_rejected", registryRejected)
            .put("old_generation_input_rejected", staleInput).put("ports_released", true).toString())
        if (formal) {
            val stop = JSONObject().put("old_capture_rejected", registryRejected).put("old_generation_input_rejected", staleInput)
                .put("ports_released", true).put("service_stopped", true).put("closed", ui.app.media.state.value.phase == "closed")
            formalRound.put("stop", stop).put("ui", ui.formalUi.snapshot())
            File(ui.evidence, "formal-host-$attempt.json").writeText(formalRound.toString(2))
            formalRounds.put(formalRound)
        }
        bridge?.let { saveStreamConfiguration("closed", JSONObject(it.capabilityObservation())) }
        fixture?.close(); fixture = null
        return HostStopObservation(ui.app.media.state.value.phase == "closed", registryRejected, staleInput)
    }
    override fun frameworkStopAndAwaitOwnerReleased(): HostStopObservation {
        val old = previous
        val id = requireNotNull(ui.app.media.authorizationForVerification())
        val bridge = requireNotNull(ui.app.media.captureForVerification())
        bridge.stopProjectionForVerification()
        ui.await("MediaProjection 框架停止并完成 owner 回收", 30_000) {
            ui.app.media.state.value.phase == "closed" && ui.app.media.state.value.captureId == 0L
        }
        val oldCaptureRejected = !ui.app.native.call {
            it.androidMediaIsAuthorized(id, old.mediaId.toULong(), old.generation.toULong(), it.platformToken())
        }
        val oldInputRejected = !bridge.input(old.mediaId, old.generation, 1, 0.5, 0.5, 0, 0, 0, 0, 0, 1.0, byteArrayOf())
        ui.await("Projection 前台服务退出", 5_000) {
            @Suppress("DEPRECATION")
            ui.context.getSystemService(android.app.ActivityManager::class.java)
                .getRunningServices(Int.MAX_VALUE).none { it.service.className == ProjectionService::class.java.name }
        }
        File(ui.evidence, "framework-stop.json").writeText(JSONObject()
            .put("capture_id", old.captureId).put("owner_revoked", oldCaptureRejected)
            .put("old_input_rejected", oldInputRejected).put("service_stopped", true).toString())
        return HostStopObservation(ui.app.media.state.value.phase == "closed", oldCaptureRejected, oldInputRejected, old.captureId)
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
        val bridge = requireNotNull(ui.app.media.captureForVerification())
        val nonce = UUID.randomUUID().toString()
        fixture?.close()
        fixture = ActivityScenario.launch(Intent(ui.context, CloudMediaFixtureActivity::class.java).putExtra("nonce", nonce))
        val fixtureFile = File(ui.directory, "fixture.json")
        ui.await("旋转输入夹具", 5_000) {
            runCatching { JSONObject(fixtureFile.readText()).getString("nonce") == nonce }.getOrDefault(false)
        }
        fixtureFile.writeText(JSONObject(fixtureFile.readText()).put("attempt", attempt).toString())
        val hostObservationFile = File(ui.directory, "host-observation.json")
        ui.await("旋转输入基线", 5_000) {
            runCatching { JSONObject(hostObservationFile.readText()).getString("nonce") == nonce }.getOrDefault(false)
        }
        val baselineClicks = JSONObject(hostObservationFile.readText()).getInt("clicks")
        val before = JSONObject(bridge.capabilityObservation())
        fun geometryChanged(): Boolean {
            val now = JSONObject(bridge.capabilityObservation())
            return now.getInt("rotation_degrees") != before.getInt("rotation_degrees") ||
                now.getInt("display_width") != before.getInt("display_width") ||
                now.getInt("display_height") != before.getInt("display_height")
        }
        ui.device.setOrientationNatural()
        val naturalDeadline = SystemClock.elapsedRealtime() + 5_000
        while (!geometryChanged() && SystemClock.elapsedRealtime() < naturalDeadline) SystemClock.sleep(100)
        if (!geometryChanged()) ui.device.setOrientationLeft()
        restoreNaturalOrientation = true
        ui.await("旋转后显示尺寸更新", 15_000) { geometryChanged() }
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var after = JSONObject(bridge.capabilityObservation())
        while (SystemClock.elapsedRealtime() < deadline &&
            (after.getInt("capture_width") != after.getInt("display_width") ||
                after.getInt("capture_height") != after.getInt("display_height"))) {
            SystemClock.sleep(100)
            after = JSONObject(bridge.capabilityObservation())
        }
        // 屏幕捕获尺寸未回到默认显示尺寸时，输入必须关闭；尺寸吻合且无障碍可用时，另一端实点夹具按钮。
        requireNotNull(fixture).onActivity { }
        val resizedFixture = JSONObject(fixtureFile.readText())
        check(resizedFixture.getString("nonce") == nonce) { "旋转后输入夹具已更换" }
        fixtureFile.writeText(resizedFixture.put("attempt", attempt).toString())
        val fullDisplay = after.getInt("capture_width") == after.getInt("display_width") &&
            after.getInt("capture_height") == after.getInt("display_height")
        val geometrySafe = !after.getBoolean("input_available") ||
            (after.getBoolean("input_mappable") && fullDisplay)
        val resizeObserved = android.os.Build.VERSION.SDK_INT < 34 ||
            after.getInt("resize_callbacks") > before.getInt("resize_callbacks")
        var rotatedInputVerified = !after.getBoolean("input_available")
        if (after.getBoolean("input_available")) {
            val response = command("input_after_rotation", JSONObject().put("nonce", nonce)
                .put("baseline_clicks", baselineClicks))
            rotatedInputVerified = response.getString("nonce") == nonce && response.getInt("clicks") > baselineClicks
        }
        File(ui.evidence, "display-resize.json").writeText(JSONObject().put("before", before).put("after", after)
            .put("full_display_dimensions_match", fullDisplay).put("resize_callback_observed", resizeObserved)
            .put("rotated_input_verified_from_returned_pixels", rotatedInputVerified).toString(2))
        return ui.app.media.state.value.captureId > 0 && ui.app.media.state.value.phase != "closed" &&
            fullDisplay && geometrySafe && rotatedInputVerified && resizeObserved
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
    private fun command(kind: String, details: JSONObject = JSONObject()): JSONObject {
        val id = UUID.randomUUID().toString()
        File(ui.directory, "peer-command.json").writeText(JSONObject().put("attempt", attempt).put("id", id)
            .put("command", kind).put("details", details).toString())
        var result: JSONObject? = null
        ui.await("真实客户端 $kind", if (formal) 45_000 else 15_000) {
            result = runCatching { JSONObject(File(ui.directory, "peer-observation.json").readText()) }.getOrNull()
            result?.optString("attempt") == attempt && result?.optString("id") == id
        }
        return requireNotNull(result)
    }
    internal fun saveFormalRounds() {
        check(formal && formalRounds.length() == 2)
        check(formalRounds.getJSONObject(0).getString("attempt") != formalRounds.getJSONObject(1).getString("attempt"))
        check(formalRounds.getJSONObject(0).getJSONObject("context").getString("session_id") !=
            formalRounds.getJSONObject(1).getJSONObject("context").getString("session_id"))
        File(ui.evidence, "formal-host-rounds.json").writeText(JSONObject().put("rounds", formalRounds).toString(2))
    }
    internal fun rememberCaptureForVerification(bridge: HostCaptureBridge) {
        previous = ui.app.media.state.value; observedCapture = bridge
        configurationContext = io.github.chenming0v0.oreach.android.media.StreamConfigurationEvidence.context(ui.app)
        saveStreamConfiguration("revoke-stage", JSONObject(bridge.capabilityObservation()))
    }
    internal fun saveConfigurationRevocation(stage: String, bridge: HostCaptureBridge, stopped: HostStopObservation) {
        val value = JSONObject(bridge.capabilityObservation()).put("stage", stage).put("capture_id", previous.captureId)
            .put("context", configurationContext).put("closed", stopped.closed)
            .put("old_capture_rejected", stopped.oldCaptureRejected).put("old_input_rejected", stopped.oldGenerationInputRejected)
            .put("reconfigure_rejected", runCatching { bridge.configureStream(1280, 720, 30, 8000) }.isFailure)
            .put("status", "passed")
        io.github.chenming0v0.oreach.android.media.StreamConfigurationEvidence.save("host-stop", attempt, value)
    }
    internal fun captureBridge() = requireNotNull(ui.app.media.captureForVerification())
    internal fun streamConfigurationObservation(): JSONObject = JSONObject(captureBridge().capabilityObservation()).also {
        it.put("capture_id", ui.app.media.state.value.captureId)
    }
    private fun saveStreamConfiguration(stage: String, observed: JSONObject) {
        observed.put("capture_id", previous.captureId).put("attempt", attempt).put("stage", stage)
            .put("context", configurationContext)
        ui.app.media.state.value.snapshot.takeIf { it.isNotEmpty() }?.let {
            observed.put("statistics", JSONObject(it).getJSONObject("statistics"))
        }
        if (configurationBudget != null) observed.put("requested_budget_kbps", configurationBudget)
            .put("binding", io.github.chenming0v0.oreach.android.media.StreamConfigurationEvidence.binding())
        File(ui.evidence, "stream-configuration-$stage.json").writeText(observed.toString(2))
        File(ui.evidence, "stream-configuration-$attempt-$stage.json").writeText(observed.toString(2))
    }
    override fun close() {
        if (formal && attempt.isNotBlank() && !formalRound.has("stop")) {
            formalRound.put("attempt", attempt).put("ui", ui.formalUi.snapshot())
            File(ui.evidence, "formal-host-$attempt.json").writeText(formalRound.toString(2))
        }
        try { runBlocking { ui.app.media.state.value.authorization?.let { auth ->
            ui.app.mediaPort.interrupt(auth); ui.app.sessions.request("disconnect", "{}"); ui.app.mediaPort.release(auth)
        } } } finally { fixture?.close(); ui.close() }
    }
}
