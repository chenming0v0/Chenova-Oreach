// SPDX-License-Identifier: AGPL-3.0-only
#![allow(dead_code)]
use oreach_tunnel::{Socket, TunnelEngine};
use serde_json::Value;
use std::time::{Duration, Instant};
/// 只用于对真实连接注入过旧/非法业务消息；不生成测试lease。
pub struct Raw {
    pub socket: Socket,
    pub runtime: TunnelEngine,
}
impl Raw {
    pub fn send(&self, value: Value) {
        let body = zeroize::Zeroizing::new(serde_json::to_vec(&value).unwrap());
        let mut frame = zeroize::Zeroizing::new(Vec::new());
        frame.extend_from_slice(&(body.len() as u32).to_be_bytes());
        frame.extend_from_slice(&body);
        let mut offset = 0;
        while offset < frame.len() {
            let n = self
                .socket
                .write(&frame[offset..], None, 2000, None)
                .unwrap();
            assert!(n > 0);
            offset += n;
        }
    }
    fn exact(&self, size: usize) -> Vec<u8> {
        let mut bytes = vec![0; size];
        let mut offset = 0;
        let deadline = Instant::now() + Duration::from_secs(10);
        while offset < size {
            assert!(Instant::now() < deadline);
            match self.socket.read(&mut bytes[offset..], 100, None) {
                Ok(n) => {
                    assert!(n.count > 0);
                    offset += n.count;
                }
                Err(e) if e.code == "timeout" => {}
                Err(e) => panic!("{}", e.code),
            }
        }
        bytes
    }
    pub fn receive(&self) -> Value {
        let size = u32::from_be_bytes(self.exact(4).try_into().unwrap()) as usize;
        assert!(size > 0 && size <= 65536);
        serde_json::from_slice(&self.exact(size)).unwrap()
    }
}
impl Drop for Raw {
    fn drop(&mut self) {
        let _ = self.socket.close();
    }
}
