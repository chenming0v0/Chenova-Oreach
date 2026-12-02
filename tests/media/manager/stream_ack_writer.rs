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
    let mut bytes = Vec::new();
    let summary = records(&mut bytes, &json!({}), receiver).unwrap();
    assert_eq!(summary["count"], 1);
    assert!(capture.sender.lock().unwrap().is_none());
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
