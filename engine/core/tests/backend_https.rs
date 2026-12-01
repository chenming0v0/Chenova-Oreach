// SPDX-License-Identifier: AGPL-3.0-only
use oreach_core::{Engine, Error};
use rcgen::{CertificateParams, KeyPair};
use rustls::pki_types::PrivatePkcs8KeyDer;
use rustls::{ServerConfig, ServerConnection, StreamOwned};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::net::TcpListener;
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

struct Server {
    url: String,
    pem: String,
    pin: String,
    request: mpsc::Receiver<Vec<u8>>,
    join: JoinHandle<()>,
}

fn server(name: &str, status: &str, body: &str, extra: &str, expired: bool) -> Server {
    let mut params = CertificateParams::new(vec![name.to_owned()]).unwrap();
    if expired {
        params.not_before = rcgen::date_time_ymd(2000, 1, 1);
        params.not_after = rcgen::date_time_ymd(2001, 1, 1);
    }
    let key = KeyPair::generate().unwrap();
    let cert = params.self_signed(&key).unwrap();
    let pem = cert.pem();
    let pin = Sha256::digest(cert.der().as_ref())
        .iter()
        .map(|v| format!("{v:02x}"))
        .collect();
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let config = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .unwrap()
        .with_no_client_auth()
        .with_single_cert(
            vec![cert.der().clone()],
            PrivatePkcs8KeyDer::from(key.serialize_der()).into(),
        )
        .unwrap();
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    listener.set_nonblocking(true).unwrap();
    let url = format!(
        "https://127.0.0.1:{}",
        listener.local_addr().unwrap().port()
    );
    let response = format!("HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n{extra}\r\n{body}", body.len());
    let (tx, request) = mpsc::sync_channel(1);
    let join = thread::spawn(move || {
        let deadline = Instant::now() + Duration::from_secs(12);
        let socket = loop {
            match listener.accept() {
                Ok((socket, _)) => break socket,
                Err(error)
                    if error.kind() == std::io::ErrorKind::WouldBlock
                        && Instant::now() < deadline =>
                {
                    thread::sleep(Duration::from_millis(10))
                }
                _ => return,
            }
        };
        // Windows 上 accept 出的 socket 继承 listener 的非阻塞标志，Linux 会清掉。
        socket.set_nonblocking(false).unwrap();
        socket
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        socket
            .set_write_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        let mut tls = StreamOwned::new(ServerConnection::new(Arc::new(config)).unwrap(), socket);
        let mut bytes = Vec::new();
        loop {
            let mut chunk = [0u8; 1024];
            match tls.read(&mut chunk) {
                Ok(0) => break,
                Err(error) => {
                    eprintln!("测试HTTPS服务端读取失败: {error}");
                    break;
                }
                Ok(n) => {
                    bytes.extend_from_slice(&chunk[..n]);
                    if bytes.windows(4).any(|v| v == b"\r\n\r\n") {
                        break;
                    }
                }
            }
        }
        if !bytes.is_empty() {
            let _ = tx.send(bytes);
            tls.write_all(response.as_bytes())
                .expect("测试HTTPS响应写入失败");
            tls.conn.send_close_notify();
            tls.flush().expect("测试HTTPS响应与TLS关闭通知发送失败");
        }
    });
    Server {
        url,
        pem,
        pin,
        request,
        join,
    }
}

fn call(engine: &Engine, input: Value) -> Result<Value, Error> {
    engine
        .request("backend", &input.to_string())
        .map(|text| serde_json::from_str(&text).unwrap())
}

#[test]
fn pinned_https_roundtrip_and_origin_credentials_are_isolated() {
    let engine = Engine::new(None).unwrap();
    let first = server("127.0.0.1", "200 OK", "{\"ok\":true}", "", false);
    assert_eq!(
        call(
            &engine,
            json!({"url":first.url,"fingerprint":first.pin,"certificate_pem":first.pem,
        "method":"GET","path":"/v0/meta","token":"test-token"})
        )
        .unwrap()["ok"],
        true
    );
    assert!(
        String::from_utf8(first.request.recv_timeout(Duration::from_secs(2)).unwrap())
            .unwrap()
            .to_ascii_lowercase()
            .contains("authorization: bearer test-token")
    );
    first.join.join().unwrap();
    let second = server("127.0.0.1", "200 OK", "{\"second\":true}", "", false);
    assert!(call(
        &engine,
        json!({"url":second.url,"fingerprint":second.pin,"method":"GET","path":"/v0/meta"})
    )
    .is_ok());
    assert!(
        !String::from_utf8(second.request.recv_timeout(Duration::from_secs(2)).unwrap())
            .unwrap()
            .to_ascii_lowercase()
            .contains("authorization:")
    );
    second.join.join().unwrap();
}

#[test]
fn wrong_pin_name_expiry_and_untrusted_ca_never_send_credentials() {
    for case in ["pin", "name", "expiry", "ca"] {
        let server = server(
            if case == "name" {
                "wrong.example"
            } else {
                "127.0.0.1"
            },
            "200 OK",
            "{}",
            "",
            case == "expiry",
        );
        let mut input =
            json!({"url":server.url,"method":"GET","path":"/v0/meta","token":"must-not-be-sent"});
        if case != "ca" {
            input["fingerprint"] = json!(if case == "pin" {
                "00".repeat(32)
            } else {
                server.pin
            });
        }
        assert!(
            call(&Engine::new(None).unwrap(), input).is_err(),
            "证书检查必须阻断 {case}"
        );
        server.join.join().unwrap();
        assert!(
            server.request.try_recv().is_err(),
            "TLS 验证失败不得发送 HTTP 请求"
        );
    }
}

#[test]
fn redirects_errors_and_invalid_json_are_failures() {
    for (status, body, extra) in [
        (
            "302 Found",
            "{}",
            "Location: https://127.0.0.1:9/v0/stolen\r\n",
        ),
        ("401 Unauthorized", "{\"token\":\"do-not-echo\"}", ""),
        ("200 OK", "not json", ""),
    ] {
        let server = server("127.0.0.1", status, body, extra, false);
        let error = call(
            &Engine::new(None).unwrap(),
            json!({"url":server.url,"fingerprint":server.pin,"method":"GET","path":"/v0/meta"}),
        )
        .unwrap_err();
        assert!(!error.to_string().contains("do-not-echo"));
        server.join.join().unwrap();
    }
}

#[test]
fn reject_http_origin_credentials_and_path_escapes_before_network() {
    let engine = Engine::new(None).unwrap();
    for (url, path) in [
        ("http://localhost", "/v0/meta"),
        ("https://user:pass@localhost", "/v0/meta"),
        ("https://localhost/base", "/v0/meta"),
        ("https://localhost", "/v0/../secret"),
        ("https://localhost", "/v0/%2e%2e/secret"),
        ("https://localhost", "//other/v0/meta"),
        ("https://localhost", "/v0evil"),
        ("https://localhost", "/v0/\\evil"),
    ] {
        assert_eq!(
            call(&engine, json!({"url":url,"method":"GET","path":path}))
                .unwrap_err()
                .code,
            "invalid_input"
        );
    }
}
