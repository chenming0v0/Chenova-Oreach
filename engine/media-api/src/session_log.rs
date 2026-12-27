// SPDX-License-Identifier: AGPL-3.0-only
//! 由本机 Windows 装配开启的有界诊断记录；写入失败不得改变会话行为。
use std::{
    fs::{self, OpenOptions},
    io::{self, Write},
    path::{Path, PathBuf},
    sync::{Mutex, OnceLock},
    time::{SystemTime, UNIX_EPOCH},
};

const LIMIT: u64 = 2 * 1024 * 1024;
static LOG: OnceLock<Mutex<Option<PathBuf>>> = OnceLock::new();

/// 目录只来自可信本机应用配置；记录固定事件与白名单字段，不接受远程路径。
pub fn configure(directory: &Path) -> io::Result<()> {
    fs::create_dir_all(directory)?;
    *LOG.get_or_init(|| Mutex::new(None)).lock().unwrap() = Some(directory.to_owned());
    record("engine", "diagnostics.started", "format=1", true);
    Ok(())
}

pub fn enabled() -> bool {
    LOG.get()
        .and_then(|log| log.lock().ok())
        .is_some_and(|log| log.is_some())
}

/// fields 仅由固定枚举、计数和内部诊断结构组成，禁止传入请求正文或原始异常文本。
pub fn record(channel: &str, event: &str, fields: &str, durable: bool) {
    let Some(log) = LOG.get() else { return };
    let Ok(directory) = log.lock() else { return };
    let Some(directory) = directory.as_ref() else {
        return;
    };
    let _ = append(directory, channel, event, fields, durable, LIMIT);
}

fn append(
    directory: &Path,
    channel: &str,
    event: &str,
    fields: &str,
    durable: bool,
    limit: u64,
) -> io::Result<()> {
    if !matches!(channel, "engine" | "tailnet" | "host") {
        return Ok(());
    }
    let active = directory.join(format!("{channel}.log"));
    let previous = directory.join(format!("{channel}-previous.log"));
    if fs::metadata(&active).map(|m| m.len()).unwrap_or(0) >= limit {
        match fs::remove_file(&previous) {
            Ok(()) => (),
            Err(error) if error.kind() == io::ErrorKind::NotFound => (),
            Err(error) => return Err(error),
        }
        fs::rename(&active, previous)?;
    }
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis();
    let fields: String = fields
        .chars()
        .take(8192)
        .map(|c| if c == '\r' || c == '\n' { ' ' } else { c })
        .collect();
    let mut file = OpenOptions::new().create(true).append(true).open(active)?;
    writeln!(
        file,
        "unix_ms={timestamp} pid={} {event} {fields}",
        std::process::id()
    )?;
    if durable {
        file.sync_data()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    fn directory() -> PathBuf {
        let path = std::env::temp_dir().join(format!(
            "oreach-session-log-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&path).unwrap();
        path
    }
    #[test]
    fn rotation_keeps_recent_terminal_record_and_single_line_fields() {
        let path = directory();
        for _ in 0..8 {
            append(
                &path,
                "engine",
                "media.sample",
                "frames=123456789",
                false,
                180,
            )
            .unwrap();
        }
        append(
            &path,
            "engine",
            "media.stop",
            "reason=transport_lost\nnext=ignored",
            true,
            180,
        )
        .unwrap();
        let text = fs::read_to_string(path.join("engine.log")).unwrap();
        assert!(text.contains("media.stop reason=transport_lost next=ignored"));
        assert!(text.contains("unix_ms="));
        assert!(path.join("engine-previous.log").exists());
        assert_eq!(fs::read_dir(&path).unwrap().count(), 2);
        fs::remove_dir_all(path).unwrap();
    }
    #[test]
    fn invalid_channels_cannot_write_outside_log_directory() {
        let path = directory();
        append(&path, "../secret", "event", "", false, LIMIT).unwrap();
        assert_eq!(fs::read_dir(&path).unwrap().count(), 0);
        fs::remove_dir_all(path).unwrap();
    }
    #[test]
    fn long_fields_are_bounded() {
        let path = directory();
        append(
            &path,
            "host",
            "host.output",
            &"x".repeat(20000),
            false,
            LIMIT,
        )
        .unwrap();
        assert!(fs::metadata(path.join("host.log")).unwrap().len() < 8400);
        fs::remove_dir_all(path).unwrap();
    }
}
