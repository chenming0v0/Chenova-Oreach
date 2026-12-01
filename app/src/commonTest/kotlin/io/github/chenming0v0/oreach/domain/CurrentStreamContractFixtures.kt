// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 572行设计§2的完整样例；数值仅用于合同回归。 */
internal object CurrentStreamContractFixtures {
    val change = """
{
  "schema_version": 2,
  "session_id": "11111111111111111111111111111111",
  "target": {
    "schema_version": 1,
    "media_id": 42,
    "generation": 1
  },
  "request_id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "expected_stream_revision": 1,
  "options": {
    "width": 1280,
    "height": 720,
    "fps": 30,
    "bitrate_kbps": 14000,
    "codec": "h264",
    "bit_depth": 8,
    "hdr": false,
    "audio": "stereo",
    "packet_size": 1024
  }
}
""".trimIndent()

    val query = """
{
  "schema_version": 2,
  "session_id": "11111111111111111111111111111111",
  "target": {
    "schema_version": 1,
    "media_id": 42,
    "generation": 1
  },
  "request_id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
}
""".trimIndent()

    val pending = """
{
  "schema_version": 2,
  "session_id": "11111111111111111111111111111111",
  "target": {
    "schema_version": 1,
    "media_id": 42,
    "generation": 1
  },
  "request_id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "outcome": "pending",
  "phase": "awaiting_receipts",
  "stream_revision": 2,
  "applied_revision": null,
  "from_stream_revision": 1,
  "to_stream_revision": 2,
  "requested": {
    "width": 1280,
    "height": 720,
    "fps": 30,
    "bitrate_kbps": 14000,
    "codec": "h264",
    "bit_depth": 8,
    "hdr": false,
    "audio": "stereo",
    "packet_size": 1024
  },
  "capability": {
    "control_version": 2,
    "route_epoch_version": 2,
    "can_change_current": false,
    "reason": "change_in_progress"
  },
  "current_stream_usable": false,
  "cleanup_pending": false,
  "remaining_ms": 5000,
  "observed": {
    "host": null,
    "decoder": null,
    "first_presented": null,
    "measured": null
  },
  "missing_evidence": [
    "host_session_parameters",
    "decoder_output_dimensions",
    "first_new_frame"
  ],
  "error": null
}
""".trimIndent()

    val applied = """
{
  "schema_version": 2,
  "session_id": "11111111111111111111111111111111",
  "target": {
    "schema_version": 1,
    "media_id": 42,
    "generation": 1
  },
  "request_id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "outcome": "applied",
  "phase": "stable",
  "stream_revision": 2,
  "applied_revision": 2,
  "from_stream_revision": 1,
  "to_stream_revision": 2,
  "requested": {
    "width": 1280,
    "height": 720,
    "fps": 30,
    "bitrate_kbps": 14000,
    "codec": "h264",
    "bit_depth": 8,
    "hdr": false,
    "audio": "stereo",
    "packet_size": 1024
  },
  "capability": {
    "control_version": 2,
    "route_epoch_version": 2,
    "can_change_current": true,
    "reason": null
  },
  "current_stream_usable": true,
  "cleanup_pending": false,
  "remaining_ms": null,
  "observed": {
    "host": {
      "source": "sunshine_encoder_session",
      "process_instance": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
      "session_serial": 2,
      "config_revision": 7,
      "probe_round": 3,
      "encoder": "libx264",
      "backend": "software",
      "rtsp_budget_kbps": 14000,
      "rtsp_encoder_bitrate_kbps": 11800,
      "accepted": {
        "width": 1280,
        "height": 720,
        "fps": 30,
        "encoder_bitrate_bps": 11800000
      },
      "actual": {
        "width": 1280,
        "height": 720,
        "fps_num": 30,
        "fps_den": 1,
        "encoder_bitrate_bps": 11800000
      },
      "first_idr_pts_us": null
    },
    "decoder": {
      "source": "avcodec_receive_frame",
      "sink_instance": 12,
      "decoder_serial": 1,
      "frame_index": 3,
      "pts_us": 100000,
      "coded_width": 1280,
      "coded_height": 720,
      "visible_width": 1280,
      "visible_height": 720,
      "implementation": "moonlight-h264-software"
    },
    "first_presented": {
      "sink_instance": 12,
      "decoder_serial": 1,
      "frame_index": 3,
      "pts_us": 100000,
      "monotonic_us": 9090000
    },
    "measured": null
  },
  "missing_evidence": [],
  "error": null
}
""".trimIndent()

    val failed = """
{
  "schema_version": 2,
  "session_id": "11111111111111111111111111111111",
  "target": {
    "schema_version": 1,
    "media_id": 42,
    "generation": 1
  },
  "request_id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "outcome": "failed",
  "phase": "stopping",
  "stream_revision": 2,
  "applied_revision": null,
  "from_stream_revision": 1,
  "to_stream_revision": 2,
  "requested": {
    "width": 1280,
    "height": 720,
    "fps": 30,
    "bitrate_kbps": 14000,
    "codec": "h264",
    "bit_depth": 8,
    "hdr": false,
    "audio": "stereo",
    "packet_size": 1024
  },
  "capability": {
    "control_version": 2,
    "route_epoch_version": 2,
    "can_change_current": false,
    "reason": "session_stopping"
  },
  "current_stream_usable": false,
  "cleanup_pending": true,
  "remaining_ms": null,
  "observed": {
    "host": null,
    "decoder": null,
    "first_presented": null,
    "measured": null
  },
  "missing_evidence": [
    "host_session_parameters",
    "decoder_output_dimensions",
    "first_new_frame"
  ],
  "error": {
    "code": "receipt_timeout",
    "stage": "awaiting_receipts",
    "detail": "新流实际参数与首帧回执未在期限内齐备",
    "retryable": false
  }
}
""".trimIndent()

    val unsupported = """
{
  "schema_version": 2,
  "session_id": "11111111111111111111111111111111",
  "target": {
    "schema_version": 1,
    "media_id": 42,
    "generation": 1
  },
  "request_id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "outcome": "unsupported",
  "phase": "stable",
  "stream_revision": 1,
  "applied_revision": null,
  "from_stream_revision": 1,
  "to_stream_revision": null,
  "requested": {
    "width": 1280,
    "height": 720,
    "fps": 30,
    "bitrate_kbps": 14000,
    "codec": "h264",
    "bit_depth": 8,
    "hdr": false,
    "audio": "stereo",
    "packet_size": 1024
  },
  "capability": {
    "control_version": 1,
    "route_epoch_version": 1,
    "can_change_current": false,
    "reason": "peer_stream_change_unsupported"
  },
  "current_stream_usable": true,
  "cleanup_pending": false,
  "remaining_ms": null,
  "observed": {
    "host": null,
    "decoder": null,
    "first_presented": null,
    "measured": null
  },
  "missing_evidence": [],
  "error": {
    "code": "peer_stream_change_unsupported",
    "stage": "validate",
    "detail": "本次批准未协商流切换v2",
    "retryable": false
  }
}
""".trimIndent()

}
