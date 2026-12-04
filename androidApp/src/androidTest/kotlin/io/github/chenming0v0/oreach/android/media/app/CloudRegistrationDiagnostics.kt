// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import android.util.Log
import io.github.chenming0v0.oreach.ffi.EngineException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** 仅记录亲自观察到的阶段及白名单标量；原始响应、账号和异常详情不进入证据。 */
internal class CloudRegistrationDiagnostics(private val directory: File) {
    enum class Stage {
        open_started, login_requested, login_validated, store_written,
        activity_launch_requested, activity_resumed, registration_wait_started, registration_observed,
    }

    private val attempts = JSONArray()
    val attemptNumber: Int get() = attempts.length()
    private var current = JSONObject()
    private var startedAt = 0L
    private var lastWriteAt = 0L
    private var polls = 0
    private var errors = 0

    fun begin(): Int {
        startedAt = SystemClock.elapsedRealtime()
        polls = 0
        errors = 0
        current = JSONObject().put("attempt", attempts.length() + 1).put("outcome", "pending")
            .put("started_at_epoch_ms", System.currentTimeMillis()).put("stages", JSONArray())
        attempts.put(current)
        stage(Stage.open_started)
        return attemptNumber
    }

    fun stage(value: Stage) {
        current.put("last_stage", value.name)
        current.getJSONArray("stages").put(JSONObject().put("stage", value.name).put("elapsed_ms", elapsed()))
        persist()
    }

    fun storage(profileMatches: Boolean, selectedMatches: Boolean, tokenMatches: Boolean,
                expiryMatches: Boolean, loginTimePresent: Boolean, registrationPaused: Boolean) {
        current.put("storage", JSONObject().put("profile_matches", profileMatches)
            .put("selected_matches", selectedMatches).put("token_matches", tokenMatches)
            .put("expiry_matches", expiryMatches).put("login_time_present", loginTimePresent)
            .put("registration_paused", registrationPaused))
        persist()
    }

    fun storageError(error: Throwable) {
        current.put("storage_error", failure(error))
        persist()
    }

    fun response(value: JSONObject, registered: Boolean) {
        polls++
        val statusError = value.optJSONObject("error")
        val observed = JSONObject().put("elapsed_ms", elapsed()).put("registered", registered)
            .put("profile_matches", value.optString("profile_id") == "media75")
            .put("lease_present", !value.isNull("lease"))
            .put("status_error_code", if (statusError == null) JSONObject.NULL else safeCode(statusError.optString("code")))
        for (key in listOf("expires_at", "listening_until", "polling_until")) {
            (value.opt(key) as? Number)?.let { observed.put(key, it.toLong()) }
        }
        current.put("last_status", observed)
        current.put("last_poll", JSONObject().put("elapsed_ms", elapsed()).put("result", "response"))
        persist(force = false)
    }

    fun pollError(error: Throwable) {
        polls++
        errors++
        val observed = failure(error).put("elapsed_ms", elapsed())
        current.put("last_error", observed)
        current.put("last_poll", JSONObject().put("elapsed_ms", elapsed()).put("result", "error"))
        persist(force = false)
    }

    fun registered() {
        current.put("outcome", "registered")
        stage(Stage.registration_observed)
    }

    fun failed(error: Throwable) {
        val timedOut = error is IllegalStateException && error.message == "等待 真实注册 超时"
        current.put("outcome", if (timedOut) "timeout" else "error")
        current.put("failure", if (timedOut) JSONObject().put("kind", "wait").put("code", "timeout") else failure(error))
        persist()
    }

    fun accountUi(flags: Set<String>, codes: Set<String>) {
        val value = JSONObject().put("elapsed_ms", elapsed())
        for (key in listOf("token_pending_visible", "backend_unavailable_visible", "busy_visible",
                "registered_device_visible", "verification_action_visible")) {
            value.put(key, key in flags)
        }
        value.put("notice_codes", JSONArray(codes.map(::safeCode).distinct().sorted()))
        current.put("account_ui", value)
        persist()
    }

    fun accountUiError(error: Throwable) {
        current.put("account_ui_error", failure(error))
        persist()
    }

    private fun elapsed() = SystemClock.elapsedRealtime() - startedAt

    private fun persist(force: Boolean = true) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastWriteAt < 1000) return
        current.put("elapsed_ms", elapsed()).put("poll_count", polls).put("poll_error_count", errors)
        try {
            File(directory, "registration.json").writeText(JSONObject().put("schema_version", 1)
                .put("attempts", attempts).toString(2))
            lastWriteAt = now
        } catch (_: Exception) {
            // 诊断I/O失败不能替换原始注册失败，也不能把异常原文写进logcat。
            Log.w("CloudRegistration", "registration_diagnostics_write_failed")
        }
    }

    private fun failure(error: Throwable): JSONObject = when (error) {
        is EngineException.Failure -> JSONObject().put("kind", "engine").put("code", safeCode(error.code))
        is JSONException -> JSONObject().put("kind", "json").put("code", "invalid_response")
        is CancellationException -> JSONObject().put("kind", "cancelled").put("code", "cancelled")
        is IOException -> JSONObject().put("kind", "io").put("code", "io")
        else -> JSONObject().put("kind", "other").put("code", "unknown")
    }

    private fun safeCode(value: String): String = value.takeIf { it in setOf(
        "unauthorized", "invalid_credentials", "invalid_input", "invalid_response", "invalid_state",
        "identity_changed", "device_configuration", "source_mismatch", "official_not_configured",
        "permission_denied", "certificate", "fingerprint", "rate_limited", "timeout", "unavailable",
        "unsupported", "cancelled", "busy", "io", "internal", "not_found",
    ) } ?: "unknown"
}
