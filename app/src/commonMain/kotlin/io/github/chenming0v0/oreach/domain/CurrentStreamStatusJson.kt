// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject

internal object CurrentStreamStatusJson {
    fun parse(raw: String): CurrentStreamStatus {
        val v = CurrentStreamJson(CurrentStreamJson.objectValue(raw),
            "schema_version session_id target request_id outcome phase stream_revision applied_revision from_stream_revision to_stream_revision requested capability current_stream_usable cleanup_pending remaining_ms observed missing_evidence error")
        require(v.int("schema_version") == 2)
        val outcome = CurrentStreamOutcome.entries.firstOrNull { it.wire == v.text("outcome") }
            ?: throw IllegalArgumentException("未知流切换结果")
        val phase = CurrentStreamPhase.entries.firstOrNull { it.wire == v.text("phase") }
            ?: throw IllegalArgumentException("未知流切换阶段")
        return CurrentStreamStatus(v.text("session_id"), target(v.objectValue("target")), v.nullableText("request_id"),
            outcome, phase, v.unsigned("stream_revision"), v.nullableUnsigned("applied_revision"),
            v.nullableUnsigned("from_stream_revision"), v.nullableUnsigned("to_stream_revision"),
            v.nullableObject("requested")?.let(::options), capability(v.objectValue("capability")),
            v.bool("current_stream_usable"), v.bool("cleanup_pending"), v.nullableUnsigned("remaining_ms"),
            observed(v.objectValue("observed")), v.strings("missing_evidence"), v.nullableObject("error")?.let(::error))
            .also { it.requireValid() }
    }

    fun options(value: JsonObject): CurrentStreamOptions = CurrentStreamJson(value,
        "width height fps bitrate_kbps codec bit_depth hdr audio packet_size").let {
        CurrentStreamOptions(it.int("width"), it.int("height"), it.int("fps"), it.uint("bitrate_kbps"),
            it.text("codec"), it.int("bit_depth"), it.bool("hdr"), it.text("audio"), it.int("packet_size"))
    }

    private fun target(value: JsonObject): MediaTarget = CurrentStreamJson(value, "schema_version media_id generation").let {
        require(it.int("schema_version") == 1)
        MediaTarget(it.unsigned("media_id"), it.unsigned("generation"))
    }
    private fun capability(value: JsonObject): CurrentStreamCapability = CurrentStreamJson(value,
        "control_version route_epoch_version can_change_current reason").let {
        CurrentStreamCapability(it.uint("control_version"), it.uint("route_epoch_version"), it.bool("can_change_current"), it.nullableText("reason"))
    }
    private fun error(value: JsonObject): CurrentStreamError = CurrentStreamJson(value, "code stage detail retryable").let {
        CurrentStreamError(it.text("code"), it.text("stage"), it.text("detail"), it.bool("retryable"))
    }
    private fun observed(value: JsonObject): CurrentStreamObservation = CurrentStreamJson(value, "host decoder first_presented measured").let {
        CurrentStreamObservation(it.nullableObject("host")?.let(::host), it.nullableObject("decoder")?.let(::decoder),
            it.nullableObject("first_presented")?.let(::presented), it.nullableObject("measured")?.let(::measured))
    }
    private fun host(value: JsonObject): CurrentStreamHostObservation = CurrentStreamJson(value,
        "source process_instance session_serial config_revision probe_round encoder backend rtsp_budget_kbps rtsp_encoder_bitrate_kbps accepted actual first_idr_pts_us").let {
        CurrentStreamHostObservation(it.text("source"), it.text("process_instance"), it.unsigned("session_serial"),
            it.unsigned("config_revision"), it.nullableUnsigned("probe_round"), it.text("encoder"), it.text("backend"),
            it.uint("rtsp_budget_kbps"), it.uint("rtsp_encoder_bitrate_kbps"), accepted(it.objectValue("accepted")),
            actual(it.objectValue("actual")), it.nullableUnsigned("first_idr_pts_us"))
    }
    private fun accepted(value: JsonObject): CurrentStreamAccepted = CurrentStreamJson(value, "width height fps encoder_bitrate_bps").let {
        CurrentStreamAccepted(it.int("width"), it.int("height"), it.int("fps"), it.unsigned("encoder_bitrate_bps"))
    }
    private fun actual(value: JsonObject): CurrentStreamActual = CurrentStreamJson(value, "width height fps_num fps_den encoder_bitrate_bps").let {
        CurrentStreamActual(it.nullableInt("width"), it.nullableInt("height"), it.nullableUInt("fps_num"),
            it.nullableUInt("fps_den"), it.nullableUnsigned("encoder_bitrate_bps"))
    }
    private fun decoder(value: JsonObject): CurrentStreamDecoderObservation = CurrentStreamJson(value,
        "source sink_instance decoder_serial frame_index pts_us coded_width coded_height visible_width visible_height implementation").let {
        CurrentStreamDecoderObservation(it.text("source"), it.unsigned("sink_instance"), it.unsigned("decoder_serial"),
            it.unsigned("frame_index"), it.unsigned("pts_us"), it.int("coded_width"), it.int("coded_height"),
            it.int("visible_width"), it.int("visible_height"), it.text("implementation"))
    }
    private fun presented(value: JsonObject): CurrentStreamPresentedObservation = CurrentStreamJson(value,
        "sink_instance decoder_serial frame_index pts_us monotonic_us").let {
        CurrentStreamPresentedObservation(it.unsigned("sink_instance"), it.unsigned("decoder_serial"),
            it.unsigned("frame_index"), it.unsigned("pts_us"), it.unsigned("monotonic_us"))
    }
    private fun measured(value: JsonObject): CurrentStreamMeasured = CurrentStreamJson(value,
        "stream_revision frames window_us presented_fps").let {
        CurrentStreamMeasured(it.unsigned("stream_revision"), it.unsigned("frames"), it.unsigned("window_us"), it.double("presented_fps"))
    }
}
