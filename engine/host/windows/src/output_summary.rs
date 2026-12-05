// SPDX-License-Identifier: AGPL-3.0-only
use serde_json::{json, Value};

pub(super) fn classify(message: &str) -> Option<Value> {
    let fixed = [
        ("CLIENT CONNECTED", "client_connected"),
        ("CLIENT DISCONNECTED", "client_disconnected"),
        ("Couldn't acquire next frame", "capture_frame_failed"),
        ("Failed to map texture", "texture_map_failed"),
        ("Could not convert image", "image_convert_failed"),
        ("Could not encode video packet", "encode_failed"),
        (
            "No displays were found after reenumeration!",
            "display_disappeared",
        ),
        ("Failed to locate an output device", "display_unavailable"),
        (
            "Unable to find display or encoder during startup.",
            "startup_capture_failed",
        ),
        (
            "Video failed to find working encoder",
            "encoder_unavailable",
        ),
        ("Couldn't bind", "bind_failed"),
        ("Address already in use", "port_in_use"),
    ];
    for (needle, code) in fixed {
        if message.contains(needle) {
            return Some(json!({"kind":code}));
        }
    }
    let lower = message.to_ascii_lowercase();
    for (needle, code) in [
        ("ping timeout", "ping_timeout"),
        ("connection timed out", "connection_timeout"),
        ("control stream", "control_stream_event"),
        ("enet", "enet_event"),
    ] {
        if lower.contains(needle) {
            return Some(json!({"kind":code}));
        }
    }
    let (prefix, body) = [
        "OREACH_STREAM_SESSION_V2 ",
        "OREACH_STREAM_PROBE_V1 ",
        "OREACH_STREAM_CONFIG_V1 ",
    ]
    .iter()
    .find_map(|p| message.strip_prefix(p).map(|b| (*p, b)))?;
    let value: Value = serde_json::from_str(body).ok()?;
    let event = value["event"].as_str()?;
    if ![
        "allocated",
        "configured",
        "disconnected",
        "joined",
        "failed",
        "begin",
        "end",
        "result",
    ]
    .contains(&event)
    {
        return None;
    }
    let mut fields = json!({"kind":prefix.trim(),"event":event});
    for key in [
        "sequence",
        "session_serial",
        "stream_revision",
        "round",
        "width",
        "height",
        "fps",
        "bitrate_bps",
    ] {
        if let Some(number) = value[key].as_u64() {
            fields[key] = json!(number);
        }
    }
    Some(fields)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn output_keeps_disconnect_but_never_copies_credentials() {
        let output = classify("CLIENT DISCONNECTED token=private pin=1234")
            .unwrap()
            .to_string();
        assert!(output.contains("client_disconnected"));
        assert!(!output.contains("private"));
        assert!(!output.contains("1234"));
        assert!(classify("Authorization: Bearer private").is_none());
    }
    #[test]
    fn stream_output_keeps_sequence_without_identity_or_request_fields() {
        let output = classify(r#"OREACH_STREAM_SESSION_V2 {"event":"disconnected","sequence":12,"session_serial":2,"stream_revision":1,"process_instance":"private","pin":"1234"}"#).unwrap();
        assert_eq!(output["sequence"], 12);
        assert_eq!(output["event"], "disconnected");
        assert!(output.get("process_instance").is_none());
        assert!(output.get("pin").is_none());
    }
}
