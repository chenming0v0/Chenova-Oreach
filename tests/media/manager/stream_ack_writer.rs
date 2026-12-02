// SPDX-License-Identifier: AGPL-3.0-only
use super::*;

#[test]
fn bounded_queue_never_waits_for_writer_and_marks_loss() {
    let (sender, receiver) = mpsc::sync_channel(1);
    let capture = Capture {
        sender: Mutex::new(Some(sender)),
        dropped: Arc::new(AtomicU64::new(0)),
        writer: Mutex::new(None),
    };
    let before = Instant::now();
    // 暂停消费者，确定性填满队列；生产路径只能 try_send，不能等待磁盘。
    capture.record(b"{}");
    capture.record(b"{}");
    capture.record(b"{}");
    assert!(before.elapsed() < Duration::from_secs(1));
    assert_eq!(capture.dropped.load(Ordering::Acquire), 2);
    capture.finish_receiving();
    assert!(capture.sender.lock().unwrap().is_none());
    let retained_directory = std::env::var_os("OREACH_ACK_TEST_DIRECTORY");
    let directory = retained_directory
        .clone()
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            let nonce = crate::diagnostic::nonce().unwrap();
            let id: String = nonce.iter().map(|b| format!("{b:02x}")).collect();
            std::env::temp_dir().join(format!("oreach-ack-writer-{id}"))
        });
    std::fs::create_dir(&directory).unwrap();
    let path = directory.join("queue-overflow.jsonl");
    persist(
        path.clone(),
        json!({"kind":"unit_fault_fixture"}),
        receiver,
        capture.dropped.clone(),
    );
    let seal: Value =
        serde_json::from_slice(&std::fs::read(path.with_extension("closed.json")).unwrap())
            .unwrap();
    assert_eq!(seal["status"], "failed");
    assert_eq!(seal["dropped"], 2);
    assert_eq!(seal["summary"]["count"], 1);
    assert!(!path.with_extension("pending.json").exists());
    // 专用云端入口保留原始证据；普通单测只回收自己创建的独占文件和空目录。
    if retained_directory.is_none() {
        std::fs::remove_file(&path).unwrap();
        std::fs::remove_file(path.with_extension("closed.json")).unwrap();
        std::fs::remove_dir(directory).unwrap();
    }
}

#[test]
fn flush_failure_never_produces_complete_summary() {
    struct FailFlush(Vec<u8>);
    impl Write for FailFlush {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            self.0.extend_from_slice(bytes);
            Ok(bytes.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Err(io::Error::other("定向flush故障"))
        }
    }
    let (sender, receiver) = mpsc::sync_channel(1);
    sender.send(b"{}".to_vec()).unwrap();
    drop(sender);
    let mut writer = FailFlush(vec![]);
    assert!(records(&mut writer, &json!({}), receiver).is_err());
    assert!(!writer.0.is_empty());
}
