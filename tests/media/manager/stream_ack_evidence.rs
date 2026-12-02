// SPDX-License-Identifier: AGPL-3.0-only
mod stream_support;
mod support;
use base64::{engine::general_purpose::STANDARD, Engine};
use oreach_core::media::*;
use oreach_media_api::*;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{fs, path::PathBuf, time::Duration};
use stream_support::*;
use support::*;

struct Peer {
    manager: MediaManager,
    transport: RouteTransport,
    session: ornova::MediaSession,
    stream: ornova::MediaStream,
    context: MediaContext,
}
impl Peer {
    fn new() -> Self {
        cloud();
        let host = ornova::Identity::generate().unwrap();
        let client = ornova::Identity::generate().unwrap();
        let host_key = host.public_key();
        let mut listener = ornova::DirectListener::bind_with_grant_profile(
            host,
            "127.0.0.1:0".parse().unwrap(),
            None,
            Some(client.public_key()),
            ornova::Grant::MediaSession,
            ornova::MediaControlProfile::StreamV2,
        )
        .unwrap();
        let invite = listener.invite().unwrap();
        let join = std::thread::spawn(move || {
            listener
                .accept(Duration::from_secs(10))
                .unwrap()
                .into_media()
                .unwrap()
        });
        let approved = ManualMediaInvitation::connect(
            client,
            &invite,
            host_key,
            true,
            ornova::CancelHandle::new(),
            Duration::from_secs(10),
        )
        .unwrap();
        let descriptor = approved.descriptor().clone();
        let session = join.join().unwrap();
        let stream = session.open_bi(Duration::from_secs(2)).unwrap();
        let manager = MediaManager::new(Platform::new());
        let transport = manager.authorize(approved).unwrap();
        let context = MediaContext {
            media_id: MediaSessionId(nz(700)),
            wire_media_id: WireMediaId(nz(77)),
            session_id: descriptor.id,
            generation: descriptor.generation,
        };
        let mut peer = Self {
            manager,
            transport,
            session,
            stream,
            context,
        };
        peer.send(&serde_json::to_vec(&offer(&peer.context, 47989)).unwrap());
        wait(|| peer.manager.received_offer().is_ok());
        peer
    }
    fn send(&mut self, raw: &[u8]) {
        self.stream
            .write(&(raw.len() as u32).to_be_bytes())
            .unwrap();
        // 故意分段，确认保存的是实际解帧后的 body 而非一次底层 read。
        for part in raw.chunks(37) {
            self.stream.write(part).unwrap();
        }
    }
    fn ack(&self) -> Value {
        json!({"schema":"oreach.stream-control","version":2,"session_id":self.context.session_id,
            "generation":self.context.generation,"wire_media_id":77,"request_id":"a".repeat(32),
            "from_stream_revision":1,"to_stream_revision":2,
            "body":{"kind":"result_ack","permit_id":"d".repeat(32),"status":"applied"}})
    }
    fn finish(&mut self) {
        // 此帧在 ACK 之后到达，错误角色令原认证 reader 退出；不依赖磁盘写入速度。
        self.send(&serde_json::to_vec(&json!({"schema":"oreach.media.features","version":2,
            "session_id":self.context.session_id,"generation":self.context.generation,"wire_media_id":77,
            "role":"client","features":{}})).unwrap());
        wait(|| self.transport.lease.validate().is_err());
        self.manager.shutdown().unwrap();
        self.session.close().unwrap();
    }
}

fn capture(session: &str) -> (PathBuf, Vec<Value>, Value) {
    let directory = PathBuf::from(std::env::var_os("OREACH_STREAM_ACK_DIR").unwrap());
    let mut found = None;
    wait(|| {
        for entry in fs::read_dir(&directory).unwrap() {
            let path = entry.unwrap().path();
            if !path.to_string_lossy().ends_with(".closed.json") {
                continue;
            }
            let Ok(raw) = fs::read(&path) else {
                continue;
            };
            let Ok(seal) = serde_json::from_slice::<Value>(&raw) else {
                continue;
            };
            if seal["capture"]["session_id"] == session {
                found = Some((directory.join(seal["file"].as_str().unwrap()), seal));
                return true;
            }
        }
        false
    });
    let (path, seal) = found.unwrap();
    let raw = fs::read(&path).unwrap();
    assert_eq!(seal["status"], "complete");
    assert_eq!(seal["dropped"], 0);
    assert_eq!(seal["summary"]["bytes"], raw.len());
    assert_eq!(
        seal["summary"]["sha256"],
        format!("{:x}", Sha256::digest(&raw))
    );
    let rows: Vec<Value> = std::str::from_utf8(&raw)
        .unwrap()
        .lines()
        .map(|s| serde_json::from_str(s).unwrap())
        .collect();
    assert_eq!(rows[0], seal["capture"]);
    assert_eq!(rows[0]["source_sha"], std::env::var("GITHUB_SHA").unwrap());
    assert_eq!(rows[0]["run_id"], std::env::var("GITHUB_RUN_ID").unwrap());
    assert_eq!(
        rows[0]["run_attempt"],
        std::env::var("GITHUB_RUN_ATTEMPT").unwrap()
    );
    assert_eq!(seal["summary"]["count"], rows.len() - 1);
    for (index, row) in rows[1..].iter().enumerate() {
        assert_eq!(row["sequence"], index + 1);
        let body = STANDARD
            .decode(row["raw_body_base64"].as_str().unwrap())
            .unwrap();
        assert_eq!(row["raw_size"], body.len());
        assert_eq!(row["raw_sha256"], format!("{:x}", Sha256::digest(&body)));
        assert_eq!(
            row["envelope"],
            serde_json::from_slice::<Value>(&body).unwrap()
        );
    }
    (path, rows, seal)
}

#[test]
fn default_disabled_reader_receives_without_writing() {
    assert!(std::env::var_os("OREACH_STREAM_ACK_DIR").is_none());
    let directory = PathBuf::from(std::env::var_os("OREACH_ACK_TEST_DIRECTORY").unwrap());
    assert!(!directory.exists());
    let mut peer = Peer::new();
    peer.send(&serde_json::to_vec(&peer.ack()).unwrap());
    peer.finish();
    assert!(!directory.exists());
}

#[test]
fn authenticated_reader_rejects_wrong_identity_and_retains_exact_received_bytes() {
    let mut peer = Peer::new();
    let ack = peer.ack();
    for field in ["session_id", "generation", "wire_media_id"] {
        let mut wrong = ack.clone();
        wrong[field] = if field == "session_id" {
            json!("e".repeat(32))
        } else {
            json!(99)
        };
        peer.send(&serde_json::to_vec(&wrong).unwrap());
    }
    let mut wrong_role = ack.clone();
    wrong_role["body"] = json!({"kind":"prepare","options":options(14000)});
    peer.send(&serde_json::to_vec(&wrong_role).unwrap());
    // 填满原业务邮箱后，reader 仍须接收 ACK 并处理后续认证消息。
    let mut ready = ack.clone();
    ready["body"] = json!({"kind":"ready","permit_id":"d".repeat(32),"old_session_serial":1,"prepare_ttl_ms":20000});
    for _ in 0..20 {
        peer.send(&serde_json::to_vec(&ready).unwrap());
    }
    let raw = format!(" \n{}\t", serde_json::to_string_pretty(&ack).unwrap()).into_bytes();
    peer.send(&raw);
    peer.finish();
    let (path, rows, _) = capture(&peer.context.session_id);
    assert_eq!(rows.len(), 2);
    assert_eq!(
        STANDARD
            .decode(rows[1]["raw_body_base64"].as_str().unwrap())
            .unwrap(),
        raw
    );
    assert_eq!(rows[1]["envelope"], ack);
    let text = fs::read_to_string(&path).unwrap();
    for forbidden in [
        "server_certificate_sha256",
        "pin",
        "oreach.media.features",
        "prepare",
    ] {
        assert!(!text.contains(forbidden));
    }
    // 独立发送端原始 body 随 artifact 保留，供 Python 再核验接收字节。
    fs::write(path.with_extension("sent.bin"), raw).unwrap();
}

fn two_changes() -> Fixture {
    let fixture = Fixture::new();
    for (id, from, budget) in [(11, 1, 14000), (12, 2, 8000)] {
        fixture.change(&fixture.request(id, from, budget));
        wait(|| fixture.status(None).outcome == StreamOutcomeV2::Applied);
    }
    fixture.stop();
    fixture
}

#[test]
fn enabled_collector_preserves_two_manager_changes_and_closes_on_stop() {
    let fixture = two_changes();
    let (_, rows, _) = capture(&fixture.descriptor.id);
    assert_eq!(rows.len(), 3);
    for (index, row) in rows[1..].iter().enumerate() {
        let envelope = &row["envelope"];
        assert_eq!(envelope["request_id"], format!("{:032x}", index + 11));
        assert_eq!(envelope["from_stream_revision"], index + 1);
        assert_eq!(envelope["to_stream_revision"], index + 2);
        assert_eq!(envelope["body"]["status"], "applied");
    }
    assert_eq!(fixture.status(None).outcome, StreamOutcomeV2::Stopped);
}

#[test]
fn writer_open_failure_does_not_change_media_results() {
    let path = PathBuf::from(std::env::var_os("OREACH_STREAM_ACK_DIR").unwrap());
    assert!(path.is_file());
    let fixture = two_changes();
    assert_eq!(fixture.status(None).outcome, StreamOutcomeV2::Stopped);
    assert!(path.is_file());
}
