// SPDX-License-Identifier: AGPL-3.0-or-later

//! M2 真机联调探针：启动宿主核心 → 配对 → 拉流 → 解码首帧存 PNG。
//!
//! 用法：
//!   stream-probe --host-dir <宿主核心目录> [--host 127.0.0.1] [--out frame.png]
//!                [--pin 1234] [--no-host]
//!
//! 安全开关：默认禁止运行。仅在用户明确同意真机联调时设置
//! `MOFO_ALLOW_REAL_STREAM=1` 才会真正启动宿主核心 / 发起串流。

use std::path::PathBuf;
use std::sync::{mpsc, Arc, Mutex};
use std::time::{Duration, Instant};

use mofo_audio::{AudioPlayer, AudioStats, OpusStreamConfig};
use mofo_moonlight::{AudioPacket, MoonlightSession, ServerInfo, SessionEvent, StreamConfig};
use mofo_pairing::{
    generate_pin, pair, ClientIdentity, HttpApi, LaunchOptions, PairOptions, RemoteInputKey,
};
use mofo_sunshine_host::SunshineHost;
use mofo_video::H264Decoder;

struct Args {
    sunshine_dir: Option<PathBuf>,
    host: String,
    out: PathBuf,
    pin: Option<String>,
    start_sunshine: bool,
    audio: bool,
}

fn parse_args() -> Result<Args, String> {
    let mut args = Args {
        sunshine_dir: None,
        host: "127.0.0.1".to_string(),
        out: PathBuf::from(".local/verify/m2-first-frame.png"),
        pin: None,
        start_sunshine: true,
        audio: false,
    };
    let mut iter = std::env::args().skip(1);
    while let Some(flag) = iter.next() {
        match flag.as_str() {
            "--host-dir" | "--sunshine-dir" => {
                args.sunshine_dir = Some(PathBuf::from(iter.next().ok_or("--host-dir 缺少参数")?));
            }
            "--host" => args.host = iter.next().ok_or("--host 缺少参数")?,
            "--out" => args.out = PathBuf::from(iter.next().ok_or("--out 缺少参数")?),
            "--pin" => args.pin = Some(iter.next().ok_or("--pin 缺少参数")?),
            "--no-host" | "--no-sunshine" => args.start_sunshine = false,
            "--audio" => args.audio = true,
            other => return Err(format!("未知参数: {other}")),
        }
    }
    if args.start_sunshine && args.sunshine_dir.is_none() {
        return Err("启动宿主核心时必须提供 --host-dir".to_string());
    }
    Ok(args)
}

fn choose_app(api: &HttpApi, preferred: Option<u32>) -> Result<(u32, String), String> {
    let apps = api
        .app_list()
        .map_err(|error| format!("获取应用列表失败: {error}"))?;
    if let Some(id) = preferred {
        if let Some(app) = apps.iter().find(|app| app.id == id) {
            return Ok((app.id, app.title.clone()));
        }
    }
    apps.first()
        .map(|app| (app.id, app.title.clone()))
        .ok_or_else(|| "主机没有可启动的应用".to_string())
}

fn save_png(path: &PathBuf, width: u32, height: u32, rgba: &[u8]) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).map_err(|error| format!("创建目录失败: {error}"))?;
    }
    let file = std::fs::File::create(path).map_err(|error| format!("创建 PNG 失败: {error}"))?;
    let writer = std::io::BufWriter::new(file);
    let mut encoder = png::Encoder::new(writer, width, height);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder
        .write_header()
        .map_err(|error| format!("写 PNG 头失败: {error}"))?;
    writer
        .write_image_data(rgba)
        .map_err(|error| format!("写 PNG 数据失败: {error}"))?;
    Ok(())
}

fn main() {
    if let Err(error) = run() {
        eprintln!("[probe] 失败: {error}");
        std::process::exit(1);
    }
}

fn run() -> Result<(), String> {
    if std::env::var("MOFO_ALLOW_REAL_STREAM").ok().as_deref() != Some("1") {
        return Err(
            "真机联调已禁用（用户要求）。仅在明确同意时设置 MOFO_ALLOW_REAL_STREAM=1 运行。"
                .to_string(),
        );
    }
    let args = parse_args()?;
    let started = Instant::now();
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .map_err(|error| format!("创建 tokio 运行时失败: {error}"))?;

    let mut sunshine = None;
    if args.start_sunshine {
        let root = args.sunshine_dir.clone().expect("参数已校验");
        let host = SunshineHost::new(&root);
        host.ensure_layout()
            .map_err(|error| format!("宿主核心目录无效: {error}"))?;
        host.write_config(47989)
            .map_err(|error| format!("写宿主核心配置失败: {error}"))?;
        host.set_credentials("mofo", "mofo-m2")
            .map_err(|error| format!("设置宿主核心凭据失败: {error}"))?;
        host.start()
            .map_err(|error| format!("启动宿主核心失败: {error}"))?;
        println!("[probe] 宿主核心已启动，等待配对");
        sunshine = Some(host);
    }

    let identity =
        ClientIdentity::generate().map_err(|error| format!("生成客户端身份失败: {error}"))?;
    let pin = args.pin.clone().unwrap_or_else(generate_pin);
    println!("[probe] 客户端 PIN = {pin}");

    let host_name = args.host.clone();
    let pair_pin = pin.clone();
    let (pair_tx, pair_rx) = mpsc::channel();
    let identity_for_pair = std::sync::Arc::new(identity);
    let identity_pair = identity_for_pair.clone();
    std::thread::spawn(move || {
        let options = PairOptions::new(host_name, pair_pin);
        let result = pair(&identity_pair, &options).map_err(|error| error.to_string());
        let _ = pair_tx.send(result);
    });

    if let Some(host) = sunshine.as_ref() {
        let deadline = Instant::now() + Duration::from_secs(30);
        loop {
            if Instant::now() > deadline {
                return Err("等待宿主核心配对请求超时".to_string());
            }
            match runtime.block_on(host.pending_pairings()) {
                Ok(pairings) if !pairings.is_empty() => {
                    let pending = &pairings[0];
                    println!(
                        "[probe] 批准配对: id={} name={} address={}",
                        pending.id, pending.name, pending.address
                    );
                    runtime
                        .block_on(host.approve_pairing(&pending.id, &pin, "MoFo Stream Probe"))
                        .map_err(|error| format!("批准配对失败: {error}"))?;
                    break;
                }
                Ok(_) => std::thread::sleep(Duration::from_millis(500)),
                Err(error) => {
                    eprintln!("[probe] 查询配对请求失败（继续重试）: {error}");
                    std::thread::sleep(Duration::from_millis(800));
                }
            }
        }
    }

    let paired = pair_rx
        .recv_timeout(Duration::from_secs(60))
        .map_err(|_| "配对超时".to_string())?
        .map_err(|error| format!("配对失败: {error}"))?;
    println!(
        "[probe] 配对成功：版本 {}，HTTPS 端口 {}",
        paired.server_version, paired.https_port
    );

    let api = HttpApi::new(&paired, &identity_for_pair)
        .map_err(|error| format!("创建 HTTP API 失败: {error}"))?;
    let info = api
        .server_info()
        .map_err(|error| format!("获取 serverinfo 失败: {error}"))?;
    let (app_id, app_title) = choose_app(&api, None)?;
    println!("[probe] 启动应用：{app_title} (id={app_id})");

    let input_key = RemoteInputKey::random();
    let ri_key = input_key.key;
    let ri_iv = input_key.iv;
    let launch = api
        .launch(&LaunchOptions {
            app_id,
            width: 1280,
            height: 720,
            fps: 30,
            bitrate_kbps: 6000,
            hdr: false,
            sops: true,
            input_key,
        })
        .map_err(|error| format!("launch 失败: {error}"))?;

    let server = ServerInfo {
        address: args.host.clone(),
        app_version: info.app_version,
        gfe_version: info.gfe_version,
        rtsp_session_url: Some(launch.rtsp_url),
        codec_mode_support: info.server_codec_mode_support as i32,
    };
    let config = StreamConfig {
        width: 1280,
        height: 720,
        fps: 30,
        bitrate_kbps: 6000,
        remote_input_aes_key: ri_key,
        remote_input_aes_iv: ri_iv,
        ..StreamConfig::default()
    };

    let (video_tx, video_rx) = crossbeam_channel::unbounded::<Vec<u8>>();
    let (event_tx, event_rx) = crossbeam_channel::unbounded::<SessionEvent>();
    let (audio_tx, audio_rx) = crossbeam_channel::bounded::<AudioPacket>(64);
    let audio_stats = Arc::new(Mutex::new(AudioStats::default()));
    let audio_thread = if args.audio {
        let stats = Arc::clone(&audio_stats);
        Some(std::thread::spawn(move || {
            let mut player: Option<AudioPlayer> = None;
            while let Ok(packet) = audio_rx.recv() {
                if player.is_none() {
                    player = Some(AudioPlayer::new(OpusStreamConfig {
                        sample_rate: packet.config.sample_rate,
                        channels: packet.config.channels,
                        streams: packet.config.streams,
                        coupled_streams: packet.config.coupled_streams,
                        samples_per_frame: packet.config.samples_per_frame,
                        mapping: packet.config.mapping,
                    }));
                }
                if let Some(player) = player.as_mut() {
                    if player.push_packet(&packet.data).is_ok() {
                        *stats.lock().unwrap() = player.stats();
                    }
                }
            }
            if let Some(player) = player.as_ref() {
                *stats.lock().unwrap() = player.stats();
            }
        }))
    } else {
        None
    };
    let audio_sender = if args.audio { Some(audio_tx) } else { None };
    let mut session =
        MoonlightSession::start_with_audio(server, config, video_tx, event_tx, audio_sender)
            .map_err(|error| format!("启动 Moonlight 会话失败: {error}"))?;
    println!("[probe] Moonlight 会话已启动，等待首帧");

    let mut decoder = H264Decoder::new().map_err(|error| format!("初始化解码器失败: {error}"))?;
    let deadline = Instant::now() + Duration::from_secs(45);
    let mut frame = None;
    while Instant::now() < deadline {
        while let Ok(event) = event_rx.try_recv() {
            println!("[probe] 事件: {event:?}");
        }
        if let Ok(nal) = video_rx.recv_timeout(Duration::from_millis(300)) {
            if let Ok(Some(decoded)) = decoder.decode(&nal) {
                frame = Some(decoded);
                break;
            }
        }
    }

    let Some(frame) = frame else {
        session.stop();
        let _ = api.quit();
        return Err("45 秒内未收到可解码的视频帧".to_string());
    };

    save_png(
        &args.out,
        frame.width as u32,
        frame.height as u32,
        &frame.rgba,
    )?;
    println!(
        "[probe] 首帧 {}x{} 已保存到 {}，总耗时 {:.1}s",
        frame.width,
        frame.height,
        args.out.display(),
        started.elapsed().as_secs_f32()
    );
    if args.audio {
        std::thread::sleep(Duration::from_millis(1500));
        let stats = *audio_stats.lock().unwrap();
        println!(
            "[probe] audio packets={} decoded={} dropped={} output={}",
            stats.packets, stats.decoded_frames, stats.dropped_packets, stats.output_active
        );
    }

    session.stop();
    if let Some(handle) = audio_thread {
        let _ = handle.join();
    }
    let _ = api.quit();
    if let Some(host) = sunshine {
        let _ = host.stop();
    }
    Ok(())
}
