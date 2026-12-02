// SPDX-License-Identifier: AGPL-3.0-only
//! 显式诊断采集；只接收唯一认证读者已核验的 ACK，不参与媒体结果判定。
use base64::{engine::general_purpose::STANDARD, Engine};
use oreach_media_api::*;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs::{File, OpenOptions},
    io::{self, BufWriter, Write},
    path::PathBuf,
    sync::{
        atomic::{AtomicU64, Ordering},
        mpsc, Arc, Mutex,
    },
    thread::JoinHandle,
    time::{Duration, Instant},
};

const CAPACITY: usize = 32;

pub(crate) struct Capture {
    sender: Mutex<Option<mpsc::SyncSender<Vec<u8>>>>,
    dropped: Arc<AtomicU64>,
    writer: Mutex<Option<JoinHandle<()>>>,
}

impl Capture {
    pub fn from_env(
        lease: &SessionLease,
        role: MediaRole,
        profile: StreamControlProfile,
        kind: RouteKind,
    ) -> Option<Self> {
        if role != MediaRole::Client || profile != StreamControlProfile::StreamV2 {
            return None;
        }
        let directory = PathBuf::from(std::env::var_os("OREACH_STREAM_ACK_DIR")?);
        let source = std::env::var("OREACH_STREAM_ACK_SOURCE_SHA").ok()?;
        let run = std::env::var("OREACH_STREAM_ACK_RUN_ID").ok()?;
        let attempt = std::env::var("OREACH_STREAM_ACK_RUN_ATTEMPT").ok()?;
        if !directory.is_absolute()
            || source.len() != 40
            || !source
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            || run.is_empty()
            || run.len() > 128
            || !run
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"-_.".contains(&b))
            || attempt.parse::<u64>().ok().is_none_or(|n| n == 0)
        {
            return None;
        }
        // 复用现有诊断随机数；每次实际 Auth 独占文件，禁止追加或覆盖旧运行。
        let nonce = crate::diagnostic::nonce().ok()?;
        let id: String = nonce.iter().map(|b| format!("{b:02x}")).collect();
        let header = json!({"kind":"capture_open", "schema":"oreach.stream-ack-evidence", "version":1,
            "capture_id":id, "source_sha":source, "run_id":run, "run_attempt":attempt,
            "session_id":lease.descriptor().id, "generation":lease.descriptor().generation,
            "role":role, "profile":2, "route_kind":kind, "queue_capacity":CAPACITY,
            "raw_encoding":"base64-original-json-body"});
        let path = directory.join(format!("ack-{id}.jsonl"));
        let (sender, receiver) = mpsc::sync_channel(CAPACITY);
        let dropped = Arc::new(AtomicU64::new(0));
        let failures = dropped.clone();
        let writer = std::thread::Builder::new()
            .name("oreach-stream-ack".into())
            .spawn(move || persist(path, header, receiver, failures))
            .ok()?;
        Some(Self {
            sender: Mutex::new(Some(sender)),
            dropped,
            writer: Mutex::new(Some(writer)),
        })
    }

    pub fn record(&self, raw: &[u8]) {
        if let Some(sender) = self.sender.lock().unwrap().as_ref() {
            if sender.try_send(raw.to_vec()).is_err() {
                self.dropped.fetch_add(1, Ordering::Relaxed);
            }
        }
    }

    pub fn finish_receiving(&self) {
        self.sender.lock().unwrap().take();
    }

    pub fn close(&self) {
        self.finish_receiving();
        // 慢盘不拖住媒体关闭；runner 必须另外等待真实封存文件，否则证据失败。
        let deadline = Instant::now() + Duration::from_millis(100);
        let mut slot = self.writer.lock().unwrap();
        while slot.as_ref().is_some_and(|j| !j.is_finished()) && Instant::now() < deadline {
            std::thread::sleep(Duration::from_millis(2));
        }
        if slot.as_ref().is_some_and(|j| j.is_finished()) {
            if let Some(writer) = slot.take() {
                let _ = writer.join();
            }
        }
    }
}
impl Drop for Capture {
    fn drop(&mut self) {
        self.close();
    }
}

fn line(
    writer: &mut impl Write,
    value: &Value,
    digest: &mut Sha256,
    bytes: &mut u64,
) -> io::Result<()> {
    let mut encoded = serde_json::to_vec(value)?;
    encoded.push(b'\n');
    writer.write_all(&encoded)?;
    digest.update(&encoded);
    *bytes += encoded.len() as u64;
    Ok(())
}

fn records(
    writer: &mut impl Write,
    header: &Value,
    receiver: mpsc::Receiver<Vec<u8>>,
) -> io::Result<Value> {
    let mut digest = Sha256::new();
    let mut bytes = 0;
    let mut count = 0;
    line(writer, header, &mut digest, &mut bytes)?;
    for raw in receiver {
        count += 1;
        // envelope 是原始 body 的解析投影；字节证据保留空白、字段顺序及转义。
        let envelope: Value = serde_json::from_slice(&raw)?;
        line(
            writer,
            &json!({"kind":"result_ack", "sequence":count,
            "raw_size":raw.len(), "raw_sha256":format!("{:x}", Sha256::digest(&raw)),
            "raw_body_base64":STANDARD.encode(&raw), "envelope":envelope}),
            &mut digest,
            &mut bytes,
        )?;
    }
    writer.flush()?;
    Ok(json!({"count":count, "bytes":bytes, "sha256":format!("{:x}", digest.finalize())}))
}

fn create(path: &std::path::Path) -> io::Result<File> {
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options.open(path)
}

fn persist(
    path: PathBuf,
    header: Value,
    receiver: mpsc::Receiver<Vec<u8>>,
    dropped: Arc<AtomicU64>,
) {
    let result = (|| -> io::Result<Value> {
        let mut writer = BufWriter::new(create(&path)?);
        let summary = records(&mut writer, &header, receiver)?;
        writer.get_ref().sync_all()?;
        // 封存声明必须在原始文件已 flush、sync_all 且关闭之后发布。
        drop(writer);
        Ok(summary)
    })();
    let lost = dropped.load(Ordering::Acquire);
    let mut seal = json!({"kind":"capture_closed", "capture":header, "dropped":lost,
        "status":"failed", "file":path.file_name().and_then(|p| p.to_str()), "summary":null});
    match result {
        Ok(summary) => {
            seal["summary"] = summary;
            if lost == 0 {
                seal["status"] = json!("complete");
            }
        }
        Err(_) => {
            seal["error"] = json!("capture_io_failed");
        }
    }
    // 封存文件自身也先同步、关闭，再发布；失败只能留下不被验收的 pending 文件。
    let _ = (|| -> io::Result<()> {
        let pending = path.with_extension("pending.json");
        let mut file = create(&pending)?;
        serde_json::to_writer(&mut file, &seal)?;
        file.write_all(b"\n")?;
        file.flush()?;
        file.sync_all()?;
        drop(file);
        std::fs::rename(pending, path.with_extension("closed.json"))
    })();
}

#[cfg(test)]
#[path = "../../../../tests/media/manager/stream_ack_writer.rs"]
mod tests;
