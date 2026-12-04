// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.os.SystemClock
import android.util.Log
import io.github.chenming0v0.oreach.ffi.EngineException
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** 观测实际UI引擎调用；仅输出固定阶段、白名单错误码和结构布尔值。 */
internal class CloudRegistrationRequests(directory: File, private val attempt: Int) {
    private val file = File(directory, "registration-requests.jsonl")
    private val instance = SystemClock.elapsedRealtime()
    private var sequence = 0

    suspend fun observe(operation: String, request: JSONObject, call: suspend () -> String): String {
        val stage = stage(operation, request) ?: return call()
        val id = synchronized(this) { ++sequence }
        val started = SystemClock.elapsedRealtime()
        record(stage, id, started, "started")
        try {
            val raw = call()
            response(stage, id, started, raw)
            return raw
        } catch (failure: Exception) {
            val code = when (failure) {
                is EngineException.Failure -> safeCode(failure.code)
                is CancellationException -> "cancelled"
                is IOException -> "io"
                else -> "unknown"
            }
            record(stage, id, started, "thrown", code)
            throw failure
        }
    }

    private fun response(stage: String, id: Int, started: Long, raw: String) {
        try {
            // 解析只用于诊断；生产代码仍收到完全相同的响应。
            val value = try { JSONObject(raw) } catch (_: Exception) { null }
            if (value == null) record(stage, id, started, "invalid_json", "invalid_response")
            else {
                val hasError = value.has("error") && !value.isNull("error")
                val code = if (hasError) safeCode(value.optJSONObject("error")?.optString("code")
                    ?: value.optString("code")) else null
                val shape = JSONObject()
                    .put("username_present", value.opt("username") is String && value.optString("username").isNotBlank())
                    .put("account_id_present", value.opt("account_id") is String && value.optString("account_id").isNotBlank())
                    .put("registered_true", value.opt("registered") == true)
                record(stage, id, started, if (hasError) "response_error" else "response", code, shape)
            }
        } catch (_: Exception) {
            Log.w("CloudRegistration", "registration_response_diagnostics_failed")
        }
    }

    private fun stage(operation: String, request: JSONObject): String? = when {
        operation == "backend" && request.optString("method") == "GET" && request.optString("path") == "/v0/account" -> "account_verify"
        operation == "info" -> "engine_info"
        operation == "routes" -> "routes_query"
        operation == "connect" -> "connect_request"
        operation == "control_plane" -> when (request.optString("op")) {
            "status" -> "control_status"
            "register" -> "control_register"
            "list" -> "control_list"
            "sessions" -> "control_sessions"
            "routes" -> "control_routes"
            "listen" -> "control_listen"
            "accept" -> "control_accept"
            else -> null
        }
        else -> null
    }

    @Synchronized
    private fun record(stage: String, id: Int, started: Long, outcome: String, code: String? = null, shape: JSONObject? = null) {
        try {
            file.parentFile?.mkdirs()
            val value = JSONObject().put("schema_version", 1).put("attempt", attempt)
                .put("instance_monotonic_ms", instance).put("request_id", id).put("stage", stage)
                .put("started_at_monotonic_ms", started).put("elapsed_ms", SystemClock.elapsedRealtime() - started)
                .put("observed_at_epoch_ms", System.currentTimeMillis()).put("outcome", outcome)
            code?.let { value.put("code", it) }
            shape?.let { value.put("shape", it) }
            file.appendText(value.toString() + "\n")
        } catch (_: Exception) {
            Log.w("CloudRegistration", "registration_request_diagnostics_write_failed")
        }
    }

    private fun safeCode(value: String): String = value.takeIf { it in setOf(
        "unauthorized", "invalid_credentials", "invalid_input", "invalid_response", "invalid_state",
        "identity_changed", "device_configuration", "source_mismatch", "official_not_configured",
        "permission_denied", "certificate", "fingerprint", "rate_limited", "timeout", "unavailable",
        "unsupported", "cancelled", "busy", "io", "internal", "not_found",
    ) } ?: "unknown"
}
