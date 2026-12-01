// SPDX-License-Identifier: AGPL-3.0-only
use crate::support::{cloud, tcp_clients, Endpoints, BUDGET};
use serde_json::{json, Value};
use std::{
    io::ErrorKind,
    net::{SocketAddr, UdpSocket},
    sync::{mpsc, Arc, Mutex},
    thread::{self, JoinHandle},
    time::{Duration, Instant},
};

pub const LENGTHS: [usize; 6] = [0, 1, 512, 1024, 1320, 1400];
const STAGES: usize = LENGTHS.len() + 1;
const MAX_ATTEMPTS: usize = 4;
type Workers = Vec<JoinHandle<()>>;

#[derive(Default)]
struct Progress {
    next: usize,
    sent: [usize; STAGES],
    received: [usize; STAGES],
}
struct ChannelEvidence {
    channel: &'static str,
    sides: [Mutex<Progress>; 2],
}
impl ChannelEvidence {
    fn snapshot(&self) -> Value {
        let side = |index: usize| {
            let progress = self.sides[index].lock().unwrap();
            json!({
                "ready": progress.next > 0,
                "completed_lengths": &LENGTHS[..progress.next.saturating_sub(1)],
                "sent": progress.sent,
                "received": progress.received,
            })
        };
        json!({"channel": self.channel, "client": side(0), "server": side(1)})
    }
}
pub struct Evidence(Vec<Arc<ChannelEvidence>>);
impl Evidence {
    pub fn snapshot(&self) -> Value {
        json!({
            "protocol": "ready-echo/stop-and-wait-v1",
            "stage_order": ["ready", "0", "1", "512", "1024", "1320", "1400"],
            "max_attempts_per_stage": MAX_ATTEMPTS,
            "channel_budget_ms": BUDGET.as_millis(),
            "channels": self.0.iter().map(|channel| channel.snapshot()).collect::<Vec<_>>(),
        })
    }
}

fn packets(channel: &str) -> Vec<Vec<u8>> {
    // READY 经同一 UDP socket 往返，先确认对端可读和两侧源地址映射。
    let mut packets = vec![format!("oreach-approved-udp-v1:{channel}:ready").into_bytes()];
    // 保持实际载荷长度，尤其零长度包不能用额外序号或结束标记替代。
    packets.extend(LENGTHS.map(|len| (0..len).map(|n| (n % 256) as u8).collect::<Vec<u8>>()));
    packets
}
fn packet_index(packets: &[Vec<u8>], bytes: &[u8], channel: &str) -> usize {
    packets
        .iter()
        .position(|packet| packet.as_slice() == bytes)
        .unwrap_or_else(|| {
            panic!(
                "UDP内容错误: channel={channel} received_len={}",
                bytes.len()
            )
        })
}
fn timed_out(error: &std::io::Error) -> bool {
    matches!(error.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut)
}

pub fn six_channels(endpoints: Endpoints) -> (Workers, Workers, Evidence) {
    cloud();
    let Endpoints { base, tcp, udp } = endpoints;
    assert_eq!(tcp.len(), 3);
    assert_eq!(udp.len(), 3);
    let mut servers = Endpoints {
        base,
        tcp,
        udp: Vec::new(),
    }
    .echo(true, Vec::new());
    let mut clients = tcp_clients(base, true);
    let mut evidence = Vec::new();
    for (socket, channel) in udp.into_iter().zip(["video", "control", "audio"]) {
        let port = socket.local_addr().unwrap().port();
        let trace = Arc::new(ChannelEvidence {
            channel,
            sides: std::array::from_fn(|_| Mutex::new(Progress::default())),
        });
        // 此通知只管理夹具退出；成功必须先收到全部真实 UDP echo。
        let (complete, completed) = mpsc::channel();
        let deadline = Instant::now() + BUDGET;
        let server_trace = trace.clone();
        servers.push(thread::spawn(move || {
            serve(socket, completed, server_trace, deadline)
        }));
        let client_trace = trace.clone();
        clients.push(thread::spawn(move || {
            exchange(port, client_trace, deadline);
            complete.send(()).expect("UDP服务端在最终回包确认前退出");
        }));
        evidence.push(trace);
    }
    (servers, clients, Evidence(evidence))
}

fn serve(
    socket: UdpSocket,
    completed: mpsc::Receiver<()>,
    trace: Arc<ChannelEvidence>,
    deadline: Instant,
) {
    let packets = packets(trace.channel);
    let local = socket.local_addr().unwrap();
    let mut source = None;
    let mut next = 0;
    let mut buffer = [0; 65536];
    loop {
        match completed.try_recv() {
            Ok(()) => {
                assert_eq!(
                    next, STAGES,
                    "UDP服务端缺少完整覆盖: channel={}",
                    trace.channel
                );
                return;
            }
            Err(mpsc::TryRecvError::Disconnected) => {
                panic!(
                    "UDP客户端未完成全部回包: channel={} next={next}",
                    trace.channel
                );
            }
            Err(mpsc::TryRecvError::Empty) => {}
        }
        let remaining = deadline.saturating_duration_since(Instant::now());
        assert!(
            !remaining.is_zero(),
            "UDP服务端超时: channel={} next={next}",
            trace.channel
        );
        socket
            .set_read_timeout(Some(remaining.min(Duration::from_millis(100))))
            .unwrap();
        let (n, from) = match socket.recv_from(&mut buffer) {
            Ok(value) => value,
            Err(error) if timed_out(&error) => continue,
            Err(error) => panic!(
                "UDP服务端接收失败: channel={} next={next} error={error}",
                trace.channel
            ),
        };
        assert_ne!(from.port(), local.port(), "UDP代理必须使用临时源端口");
        if let Some(old) = source {
            assert_eq!(old, from, "UDP服务端源地址发生变化");
        }
        source = Some(from);
        let index = packet_index(&packets, &buffer[..n], trace.channel);
        assert!(
            index <= next,
            "UDP请求越过未完成阶段: channel={} next={next} received={index}",
            trace.channel
        );
        // 已收到的请求可以再次 echo；重复包不推进长度覆盖或截止时间。
        if index == next {
            next += 1;
        }
        {
            let mut progress = trace.sides[1].lock().unwrap();
            progress.received[index] += 1;
            progress.next = next;
        }
        let remaining = deadline.saturating_duration_since(Instant::now());
        assert!(
            !remaining.is_zero(),
            "UDP服务端回包超时: channel={} stage={index}",
            trace.channel
        );
        socket.set_write_timeout(Some(remaining)).unwrap();
        assert_eq!(socket.send_to(&buffer[..n], from).unwrap(), n);
        trace.sides[1].lock().unwrap().sent[index] += 1;
        // 最后一包也继续提供 echo，直到客户端通过可靠的线程通知确认完成。
    }
}

fn exchange(port: u16, trace: Arc<ChannelEvidence>, deadline: Instant) {
    let packets = packets(trace.channel);
    let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
    let target = SocketAddr::new("127.0.0.2".parse().unwrap(), port);
    let mut buffer = [0; 65536];
    for (index, bytes) in packets.iter().enumerate() {
        let mut acknowledged = false;
        for attempt in 1..=MAX_ATTEMPTS {
            let now = Instant::now();
            if now >= deadline {
                break;
            }
            let until = deadline.min(now + BUDGET / MAX_ATTEMPTS as u32);
            socket.set_write_timeout(Some(until - now)).unwrap();
            assert_eq!(socket.send_to(bytes, target).unwrap(), bytes.len());
            trace.sides[0].lock().unwrap().sent[index] += 1;
            loop {
                let remaining = until.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    break;
                }
                socket.set_read_timeout(Some(remaining)).unwrap();
                let (n, from) = match socket.recv_from(&mut buffer) {
                    Ok(value) => value,
                    Err(error) if timed_out(&error) => break,
                    Err(error) => panic!(
                        "UDP客户端接收失败: channel={} stage={index} attempt={attempt} error={error}",
                        trace.channel
                    ),
                };
                assert_eq!(from, target, "UDP回包必须来自当前通道的代理端口");
                let received = packet_index(&packets, &buffer[..n], trace.channel);
                assert!(
                    received <= index,
                    "UDP回包越过当前阶段: channel={} stage={index} received={received}",
                    trace.channel
                );
                trace.sides[0].lock().unwrap().received[received] += 1;
                if received == index {
                    acknowledged = true;
                    trace.sides[0].lock().unwrap().next = index + 1;
                    break;
                }
                // 仅接纳可逐字节核对的旧 echo；它不能确认当前载荷或重置超时。
            }
            if acknowledged {
                break;
            }
        }
        assert!(
            acknowledged,
            "UDP阶段未确认: channel={} stage={index} length={} max_attempts={MAX_ATTEMPTS} evidence={}",
            trace.channel,
            bytes.len(),
            trace.snapshot()
        );
    }
}
