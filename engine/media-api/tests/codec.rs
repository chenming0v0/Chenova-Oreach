// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;
use serde_json::json;

fn capability(codec: VideoCodec, width: u32, height: u32, fps: u32) -> CodecCapability {
    CodecCapability {
        codec,
        max_width: width,
        max_height: height,
        max_fps: fps,
        bit_depths: vec![8],
        hdr: false,
        hardware: codec != VideoCodec::H264,
        implementation: "probed-backend".into(),
    }
}

fn options(codec: VideoCodec) -> StreamOptions {
    StreamOptions {
        width: 1920,
        height: 1080,
        fps: 60,
        bitrate_kbps: 20000,
        codec,
        bit_depth: 8,
        hdr: false,
        audio: AudioMode::Muted,
        packet_size: 1024,
    }
}

#[test]
fn existing_wire_shape_and_codec_tokens_are_unchanged() {
    for (codec, token) in [
        (VideoCodec::H264, "h264"),
        (VideoCodec::Hevc, "hevc"),
        (VideoCodec::Av1, "av1"),
    ] {
        let value = json!({
            "codec": token, "max_width": 1920, "max_height": 1080,
            "max_fps": 60, "bit_depths": [8], "hdr": false,
            "hardware": codec != VideoCodec::H264,
            "implementation": "probed-backend"
        });
        let cap: CodecCapability = serde_json::from_value(value.clone()).unwrap();
        assert_eq!(cap, capability(codec, 1920, 1080, 60));
        cap.validate().unwrap();
        assert_eq!(serde_json::to_value(cap).unwrap(), value);
        assert_eq!(serde_json::to_value(codec).unwrap(), token);
    }
    assert!(serde_json::from_value::<VideoCodec>(json!("h265")).is_err());
}

#[test]
fn advanced_records_are_exact_modes_not_rectangular_envelopes() {
    for codec in [VideoCodec::Hevc, VideoCodec::Av1] {
        let cap = capability(codec, 1920, 1080, 60);
        assert!(cap.supports_options(&options(codec)));
        for (width, height, fps) in [(1280, 720, 30), (1920, 1080, 30), (1920, 720, 60)] {
            assert!(!cap.supports_sdr_mode(width, height, fps));
        }
    }
    let legacy = capability(VideoCodec::H264, 1920, 1080, 60);
    assert!(legacy.supports_sdr_mode(1280, 720, 30));
    assert!(!legacy.supports_sdr_mode(1920, 1080, 61));
}

#[test]
fn auto_selection_keeps_requested_mode_and_uses_codec_priority() {
    let all: Vec<_> = [VideoCodec::H264, VideoCodec::Hevc, VideoCodec::Av1]
        .into_iter()
        .map(|codec| capability(codec, 1920, 1080, 60))
        .collect();
    assert_eq!(
        select_sdr_codec(&all, &all, 1920, 1080, 60),
        Some(VideoCodec::Av1)
    );
    assert_eq!(
        select_sdr_codec(&all, &all[..2], 1920, 1080, 60),
        Some(VideoCodec::Hevc)
    );
    assert_eq!(
        select_sdr_codec(&all, &all[..1], 1920, 1080, 60),
        Some(VideoCodec::H264)
    );
    // Do not reduce 1080p60 to 720p30 just to obtain AV1.
    let host = [all[0].clone(), capability(VideoCodec::Av1, 1280, 720, 30)];
    assert_eq!(
        select_sdr_codec(&host, &all, 1920, 1080, 60),
        Some(VideoCodec::H264)
    );
    assert_eq!(select_sdr_codec(&[], &all, 1920, 1080, 60), None);
    assert_eq!(select_sdr_codec(&all, &[], 1920, 1080, 60), None);
    assert_eq!(select_sdr_codec(&all, &all, 0, 1080, 60), None);
}

#[test]
fn multiple_probed_modes_and_implementations_are_not_deduplicated() {
    let host = [
        capability(VideoCodec::Hevc, 1280, 720, 60),
        capability(VideoCodec::Hevc, 1920, 1080, 30),
        capability(VideoCodec::Hevc, 1920, 1080, 60),
    ];
    let client = [capability(VideoCodec::Hevc, 1920, 1080, 60)];
    assert_eq!(
        select_sdr_codec(&host, &client, 1920, 1080, 60),
        Some(VideoCodec::Hevc)
    );
    assert_eq!(select_sdr_codec(&host[..2], &client, 1920, 1080, 60), None);
}

#[test]
fn invalid_unprobed_or_non_sdr_advanced_capabilities_cannot_be_selected() {
    let valid = capability(VideoCodec::Av1, 1920, 1080, 60);
    for invalid in [
        CodecCapability {
            hardware: false,
            ..valid.clone()
        },
        CodecCapability {
            max_width: 0,
            ..valid.clone()
        },
        CodecCapability {
            max_fps: 241,
            ..valid.clone()
        },
        CodecCapability {
            bit_depths: vec![],
            ..valid.clone()
        },
        CodecCapability {
            bit_depths: vec![8, 10],
            ..valid.clone()
        },
        CodecCapability {
            hdr: true,
            ..valid.clone()
        },
        CodecCapability {
            implementation: String::new(),
            ..valid.clone()
        },
    ] {
        assert_eq!(
            invalid.validate().unwrap_err().code,
            MediaErrorCode::InvalidInput
        );
        assert_eq!(
            select_sdr_codec(&[invalid], std::slice::from_ref(&valid), 1920, 1080, 60),
            None
        );
    }
    let mut requested = options(VideoCodec::Av1);
    requested.bit_depth = 10;
    assert!(!valid.supports_options(&requested));
    requested.hdr = true;
    assert!(!valid.supports_options(&requested));
}

#[test]
fn advanced_reconfiguration_preserves_the_current_codec() {
    let samples: Vec<serde_json::Value> =
        serde_json::from_str(include_str!("../schema/stream-v2-examples.json")).unwrap();
    let mut request: StreamChangeRequestV2 =
        serde_json::from_value(samples[0]["value"].clone()).unwrap();
    for codec in [VideoCodec::H264, VideoCodec::Hevc, VideoCodec::Av1] {
        request.options.codec = codec;
        assert!(request.supported_options(&request.options));
        let mut changed = request.clone();
        changed.options.codec = if codec == VideoCodec::H264 {
            VideoCodec::Hevc
        } else {
            VideoCodec::H264
        };
        assert!(!changed.supported_options(&request.options));
    }
}

#[test]
fn legacy_h264_offer_remains_valid_and_bad_probe_records_are_rejected() {
    let samples: Vec<serde_json::Value> =
        serde_json::from_str(include_str!("../schema/examples.json")).unwrap();
    let sample = samples
        .iter()
        .find(|doc| doc["type"] == "ClientStartRequest")
        .unwrap();
    let mut offer: MediaOffer = serde_json::from_value(sample["value"]["offer"].clone()).unwrap();
    let lease = LeaseDescriptor {
        id: offer.session_id.clone(),
        peer_device_id: "peer".into(),
        generation: offer.generation,
    };
    offer.validate_for(&lease).unwrap();
    assert!(offer.codecs.iter().all(|cap| cap.codec == VideoCodec::H264));
    offer
        .codecs
        .push(capability(VideoCodec::Hevc, 1920, 1080, 60));
    offer.validate_for(&lease).unwrap();
    offer.codecs.last_mut().unwrap().max_fps = 0;
    assert_eq!(
        offer.validate_for(&lease).unwrap_err().code,
        MediaErrorCode::InvalidInput
    );
}

#[test]
fn legacy_h264_advertisements_do_not_gain_new_validation_limits() {
    let mut cap = capability(VideoCodec::H264, 65535, 65535, 1000);
    cap.implementation.clear();
    cap.bit_depths = vec![8, 10];
    cap.hdr = true;
    cap.validate().unwrap();
    assert!(cap.supports_options(&options(VideoCodec::H264)));
    cap.bit_depths.clear();
    assert!(!cap.supports_options(&options(VideoCodec::H264)));
}
